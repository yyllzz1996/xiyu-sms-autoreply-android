package com.xiyu.smsautoreply

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class MatchMode(val label: String, val description: String) {
    CONTAINS("包含任意一词", "短信里出现上面任意一个词就自动回复"),
    CONTAINS_ALL("同时包含特征词", "短信里同时出现上面所有词时才自动回复（精准识别同类短信）"),
    EXACT("整条完全一致", "对方整条短信与上面的词一字不差时才回复（适合口令确认）"),
    STARTS_WITH("以该词开头", "对方短信开头是上面写的词时才回复"),
    REGEX("高级正则", "使用正则表达式匹配（仅特殊专业场景使用）")
}

enum class ExtractTargetType(val label: String, val tagWord: String) {
    ANY("任意文字或符号", "内容"),
    NUMBER("数字 / 数值（含小数）", "数值"),
    ALPHANUM("字母+数字（如编号/代码）", "字母数字"),
    CHINESE("纯中文文字", "中文"),
    LETTERS("纯英文字母", "纯字母")
}

enum class SenderScope { ALL, WHITELIST, BLACKLIST }

data class KeywordRule(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val priority: Int,
    val keywords: List<String>,
    val matchMode: MatchMode,
    val caseSensitive: Boolean,
    val replyTemplate: String,
    val approvedNames: List<String> = emptyList(),
    val nameFieldPrefix: String = "",
    val senderScope: SenderScope = SenderScope.ALL,
    val senderList: List<String> = emptyList(),
    val cooldownMinutes: Int = 10,
    val delaySeconds: Int = 1,
    val scheduleEnabled: Boolean = false,
    val scheduleStart: String = "09:00",
    val scheduleEnd: String = "18:00",
    val overrideQuietHours: Boolean = false
)

data class ReplyDecision(
    val shouldReply: Boolean,
    val ruleName: String? = null,
    val matchedKeyword: String? = null,
    val replyText: String? = null,
    val delaySeconds: Int = 0,
    val reason: String
)

object RuleEngine {
    private const val PREFS_NAME = "xiyu_sms_autoreply_prefs"
    private const val KEY_RULES_JSON = "rules_json"
    private const val KEY_MASTER_ENABLED = "master_enabled"

    val defaultRules: List<KeywordRule> = listOf(
        KeywordRule(
            id = "rule-courier",
            name = "快递 / 外卖放代收点",
            enabled = false,
            priority = 1,
            keywords = listOf("快递", "包裹", "取件", "驿站", "外卖"),
            matchMode = MatchMode.CONTAINS,
            caseSensitive = false,
            replyTemplate = "你好，我现在不太方便下楼，麻烦帮我把【触发词】放在门卫处或快递柜，非常感谢！",
            senderScope = SenderScope.ALL,
            senderList = listOf(),
            cooldownMinutes = 15,
            delaySeconds = 1,
            scheduleEnabled = false,
            scheduleStart = "08:00",
            scheduleEnd = "21:00",
            overrideQuietHours = true
        ),
        KeywordRule(
            id = "rule-driving",
            name = "开车 / 开会稍后回电",
            enabled = false,
            priority = 2,
            keywords = listOf("在哪", "到了吗", "出发了吗", "回电话"),
            matchMode = MatchMode.CONTAINS,
            caseSensitive = false,
            replyTemplate = "你好，我现在正在路上或开会（【当前时间】），看到您的消息了，大约 15 分钟内给您回电话。",
            senderScope = SenderScope.BLACKLIST,
            senderList = listOf("10086", "10010", "10000", "95588"),
            cooldownMinutes = 10,
            delaySeconds = 2,
            scheduleEnabled = false,
            scheduleStart = "09:00",
            scheduleEnd = "20:00",
            overrideQuietHours = false
        ),
        KeywordRule(
            id = "rule-order-extract",
            name = "自动提取单号并回复确认",
            enabled = false,
            priority = 3,
            keywords = listOf("订单", "单号", "工单", "运单"),
            matchMode = MatchMode.CONTAINS,
            caseSensitive = false,
            replyTemplate = "您好，已收到您发来的单号【短信里的单号】，我们会尽快为您核实处理并回复结果。",
            senderScope = SenderScope.ALL,
            senderList = listOf(),
            cooldownMinutes = 5,
            delaySeconds = 1,
            scheduleEnabled = false,
            scheduleStart = "09:00",
            scheduleEnd = "18:00",
            overrideQuietHours = false
        ),
        KeywordRule(
            id = "rule-amount-extract",
            name = "自动提取金额核对回执",
            enabled = false,
            priority = 4,
            keywords = listOf("付款", "转账", "金额", "收款", "账单"),
            matchMode = MatchMode.CONTAINS,
            caseSensitive = false,
            replyTemplate = "已收到金额【短信里的金额】元的相关通知（【当前时间】），稍后为您核对确认。",
            senderScope = SenderScope.ALL,
            senderList = listOf(),
            cooldownMinutes = 30,
            delaySeconds = 1,
            scheduleEnabled = false,
            scheduleStart = "09:00",
            scheduleEnd = "21:00",
            overrideQuietHours = false
        ),
        KeywordRule(
            id = "rule-exact-booking",
            name = "预约口令自动确认",
            enabled = false,
            priority = 5,
            keywords = listOf("预约", "确认"),
            matchMode = MatchMode.EXACT,
            caseSensitive = false,
            replyTemplate = "已收到您的「【触发词】」回复（【今天日期】 【当前时间】），稍后工作人员会与您联系确认。",
            senderScope = SenderScope.ALL,
            senderList = listOf(),
            cooldownMinutes = 30,
            delaySeconds = 0,
            scheduleEnabled = false,
            scheduleStart = "09:00",
            scheduleEnd = "21:00",
            overrideQuietHours = false
        )
    )

    @Volatile
    private var initialized = false
    private val rulesLock = Any()
    private val mutableRules = mutableListOf<KeywordRule>().apply { addAll(defaultRules) }

    var masterEnabled: Boolean = true
    var quietHoursEnabled: Boolean = false
    var quietHoursStart: String = "23:00"
    var quietHoursEnd: String = "07:30"

    // 记录 <normalizedSender:ruleId, lastReplyEpochMs> 用于冷却限频
    private val cooldownLedger = mutableMapOf<String, Long>()
    // 记录 <normalizedSender:bodyHash, lastReplyEpochMs> 防止冷却设为 0 时运营商重复广播导致同条短信连回两次
    private val duplicateBodyLedger = mutableMapOf<String, Long>()

    fun humanizeTemplate(template: String): String {
        return template
            .replace("{keyword}", "【触发词】")
            .replace("{sender}", "【对方号码】")
            .replace("{name}", "【对方号码】")
            .replace("{time}", "【当前时间】")
            .replace("{date}", "【今天日期】")
            .replace("{message}", "【原短信全文】")
    }

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(rulesLock) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            masterEnabled = prefs.getBoolean(KEY_MASTER_ENABLED, true)
            val jsonStr = prefs.getString(KEY_RULES_JSON, null)
            if (!jsonStr.isNullOrBlank()) {
                val parsed = runCatching { decodeRules(jsonStr) }.getOrNull()
                if (parsed != null) {
                    mutableRules.clear()
                    mutableRules.addAll(parsed.map(::upgradeLegacyRuleIfNeeded))
                }
            }
            initialized = true
        }
    }

    private fun upgradeLegacyRuleIfNeeded(rule: KeywordRule): KeywordRule {
        // 将旧版未改动的正则示例升级为通俗提取规则，同时把所有旧版英文花括号变量转为中文标签
        if (rule.id == "rule-order-regex" &&
            rule.matchMode == MatchMode.REGEX &&
            rule.keywords == listOf("ORD-\\d{6}", "订单\\d{6}")
        ) {
            return rule.copy(
                name = "自动提取单号并回复确认",
                keywords = listOf("订单", "单号", "工单", "运单"),
                matchMode = MatchMode.CONTAINS,
                replyTemplate = "您好，已收到您发来的单号【短信里的单号】，我们会尽快为您核实处理并回复结果。"
            )
        }
        val humanized = humanizeTemplate(rule.replyTemplate)
        return if (humanized != rule.replyTemplate) rule.copy(replyTemplate = humanized) else rule
    }

    fun getRules(): List<KeywordRule> = synchronized(rulesLock) {
        mutableRules.sortedBy { it.priority }
    }

    fun setMasterEnabled(context: Context, enabled: Boolean) {
        ensureInitialized(context)
        masterEnabled = enabled
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MASTER_ENABLED, enabled)
            .apply()
    }

    fun saveRule(context: Context, rule: KeywordRule) {
        ensureInitialized(context)
        val cleanRule = rule.copy(replyTemplate = humanizeTemplate(rule.replyTemplate))
        synchronized(rulesLock) {
            val idx = mutableRules.indexOfFirst { it.id == cleanRule.id }
            if (idx >= 0) {
                mutableRules[idx] = cleanRule
            } else {
                val nextPriority = (mutableRules.maxOfOrNull { it.priority } ?: 0) + 1
                mutableRules.add(
                    cleanRule.copy(
                        id = cleanRule.id.ifBlank { "rule-${UUID.randomUUID()}" },
                        priority = if (cleanRule.priority > 0) cleanRule.priority else nextPriority
                    )
                )
            }
            persistRulesLocked(context)
        }
    }

    fun toggleRule(context: Context, ruleId: String, enabled: Boolean) {
        ensureInitialized(context)
        synchronized(rulesLock) {
            val idx = mutableRules.indexOfFirst { it.id == ruleId }
            if (idx >= 0) {
                mutableRules[idx] = mutableRules[idx].copy(enabled = enabled)
                persistRulesLocked(context)
            }
        }
    }

    fun deleteRule(context: Context, ruleId: String) {
        ensureInitialized(context)
        synchronized(rulesLock) {
            if (mutableRules.removeAll { it.id == ruleId }) {
                persistRulesLocked(context)
            }
        }
    }

    private fun persistRulesLocked(context: Context) {
        val jsonStr = encodeRules(mutableRules)
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RULES_JSON, jsonStr)
            .apply()
    }

    private fun encodeRules(rules: List<KeywordRule>): String {
        val arr = JSONArray()
        for (r in rules) {
            val obj = JSONObject().apply {
                put("id", r.id)
                put("name", r.name)
                put("enabled", r.enabled)
                put("priority", r.priority)
                put("keywords", JSONArray(r.keywords))
                put("matchMode", r.matchMode.name)
                put("caseSensitive", r.caseSensitive)
                put("replyTemplate", r.replyTemplate)
                put("approvedNames", JSONArray(r.approvedNames))
                put("nameFieldPrefix", r.nameFieldPrefix)
                put("senderScope", r.senderScope.name)
                put("senderList", JSONArray(r.senderList))
                put("cooldownMinutes", r.cooldownMinutes)
                put("delaySeconds", r.delaySeconds)
                put("scheduleEnabled", r.scheduleEnabled)
                put("scheduleStart", r.scheduleStart)
                put("scheduleEnd", r.scheduleEnd)
                put("overrideQuietHours", r.overrideQuietHours)
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun decodeRules(jsonStr: String): List<KeywordRule> {
        val arr = JSONArray(jsonStr)
        val result = ArrayList<KeywordRule>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val kwArr = obj.optJSONArray("keywords") ?: JSONArray()
            val keywords = List(kwArr.length()) { kwArr.optString(it) }.filter { it.isNotBlank() }
            val namesArr = obj.optJSONArray("approvedNames") ?: JSONArray()
            val approvedNames = List(namesArr.length()) { namesArr.optString(it).trim() }.filter { it.isNotEmpty() }
            val nameFieldPrefix = obj.optString("nameFieldPrefix", "").trim()
            val senderArr = obj.optJSONArray("senderList") ?: JSONArray()
            val senderList = List(senderArr.length()) { senderArr.optString(it) }.filter { it.isNotBlank() }

            val matchMode = runCatching {
                MatchMode.valueOf(obj.optString("matchMode", MatchMode.CONTAINS.name))
            }.getOrDefault(MatchMode.CONTAINS)

            val senderScope = runCatching {
                SenderScope.valueOf(obj.optString("senderScope", SenderScope.ALL.name))
            }.getOrDefault(SenderScope.ALL)

            result.add(
                KeywordRule(
                    id = obj.optString("id", "rule-$i"),
                    name = obj.optString("name", "未命名规则"),
                    enabled = obj.optBoolean("enabled", true),
                    priority = obj.optInt("priority", i + 1),
                    keywords = keywords,
                    matchMode = matchMode,
                    caseSensitive = obj.optBoolean("caseSensitive", false),
                    replyTemplate = obj.optString("replyTemplate", ""),
                    approvedNames = approvedNames,
                    nameFieldPrefix = nameFieldPrefix,
                    senderScope = senderScope,
                    senderList = senderList,
                    cooldownMinutes = obj.optInt("cooldownMinutes", 10),
                    delaySeconds = obj.optInt("delaySeconds", 1),
                    scheduleEnabled = obj.optBoolean("scheduleEnabled", false),
                    scheduleStart = obj.optString("scheduleStart", "09:00"),
                    scheduleEnd = obj.optString("scheduleEnd", "18:00"),
                    overrideQuietHours = obj.optBoolean("overrideQuietHours", false)
                )
            )
        }
        return result
    }

    fun normalizePhone(phone: String): String {
        val cleaned = phone.replace(Regex("[\\s\\-()]"), "")
        return when {
            cleaned.startsWith("+86") -> cleaned.removePrefix("+86")
            cleaned.startsWith("0086") -> cleaned.removePrefix("0086")
            else -> cleaned
        }
    }

    fun evaluate(
        sender: String,
        body: String,
        rules: List<KeywordRule> = getRules(),
        now: Date = Date(),
        dryRun: Boolean = false
    ): ReplyDecision {
        if (!masterEnabled) {
            return ReplyDecision(false, reason = "自动回复总开关已关闭")
        }

        val cal = Calendar.getInstance().apply { time = now }
        val currentMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val inQuietHours = quietHoursEnabled && isWithinWindow(currentMinutes, quietHoursStart, quietHoursEnd)

        var blockedByNameRule: String? = null

        for (rule in rules.sortedBy { it.priority }) {
            if (!rule.enabled) continue
            if (rule.scheduleEnabled && !isWithinWindow(currentMinutes, rule.scheduleStart, rule.scheduleEnd)) continue
            if (!matchesSender(sender, rule.senderScope, rule.senderList)) continue

            val matchedKeyword = matchKeywords(body, rule) ?: continue
            val (nameAllowed, matchedPerson) = matchesApprovedName(body, rule)
            if (!nameAllowed) {
                if (blockedByNameRule == null) {
                    blockedByNameRule = rule.name
                }
                continue
            }

            if (inQuietHours && !rule.overrideQuietHours) {
                return ReplyDecision(false, rule.name, matchedKeyword, reason = "当前处于免打扰时段")
            }

            val normSender = normalizePhone(sender)
            val dupKey = "$normSender:${body.trim().hashCode()}"
            val lastDupAt = duplicateBodyLedger[dupKey]
            if (!dryRun && lastDupAt != null && (now.time - lastDupAt) < 30_000L) {
                return ReplyDecision(false, rule.name, matchedKeyword, reason = "30秒内相同内容短信不重复回复")
            }

            val ledgerKey = "$normSender:${rule.id}"
            val lastReplyAt = cooldownLedger[ledgerKey]
            val cooldownMs = rule.cooldownMinutes * 60_000L
            if (!dryRun && cooldownMs > 0L && lastReplyAt != null && (now.time - lastReplyAt) < cooldownMs) {
                return ReplyDecision(false, rule.name, matchedKeyword, reason = "防刷屏间隔内不重复回复")
            }

            val rendered = renderTemplate(
                template = rule.replyTemplate,
                sender = sender,
                keyword = matchedKeyword,
                body = body,
                now = now,
                matchedPerson = matchedPerson
            )
            if (!dryRun) {
                cooldownLedger[ledgerKey] = now.time
                duplicateBodyLedger[dupKey] = now.time
            }

            val hitReason = if (!matchedPerson.isNullOrBlank()) {
                "命中规则：${rule.name}（已识别认可姓名：$matchedPerson）"
            } else {
                "命中规则：${rule.name}"
            }

            return ReplyDecision(
                shouldReply = true,
                ruleName = rule.name,
                matchedKeyword = matchedKeyword,
                replyText = rendered,
                delaySeconds = rule.delaySeconds,
                reason = hitReason
            )
        }

        if (blockedByNameRule != null) {
            return ReplyDecision(
                shouldReply = false,
                ruleName = blockedByNameRule,
                reason = "已拦截：短信类型匹配「$blockedByNameRule」，但短信内未出现认可名单中的姓名"
            )
        }

        return ReplyDecision(false, reason = "未匹配任何已启用规则")
    }

    fun previewReply(
        template: String,
        sampleBody: String,
        sampleSender: String = "13800138000",
        matchedKeyword: String = "关键词",
        matchedPerson: String? = null,
        now: Date = Date()
    ): String {
        return renderTemplate(template, sampleSender, matchedKeyword, sampleBody, now, matchedPerson)
    }

    fun buildPositionalExtractTag(
        prefix: String,
        suffix: String,
        targetType: ExtractTargetType,
        fallback: String = ""
    ): String {
        val cleanPre = sanitizeDelimiterText(prefix)
        val cleanSuf = sanitizeDelimiterText(suffix)
        val core = when {
            cleanPre.isNotEmpty() && cleanSuf.isNotEmpty() ->
                "提取:“$cleanPre”到“$cleanSuf”之间的${targetType.tagWord}"
            cleanPre.isNotEmpty() ->
                "提取:“$cleanPre”后面的${targetType.tagWord}"
            cleanSuf.isNotEmpty() ->
                "提取:“$cleanSuf”前面的${targetType.tagWord}"
            else ->
                "提取:短信里的${targetType.tagWord}"
        }
        return wrapTagWithFallback(core, fallback)
    }

    fun buildNthNumberExtractTag(index: Int, isLast: Boolean = false, fallback: String = ""): String {
        val core = if (isLast) "提取:最后一个数值" else "提取:第${index.coerceAtLeast(1)}个数值"
        return wrapTagWithFallback(core, fallback)
    }

    fun buildFixedLengthExtractTag(length: Int, kindLabel: String, fallback: String = ""): String {
        val safeLen = length.coerceIn(1, 32)
        return wrapTagWithFallback("提取:${safeLen}位$kindLabel", fallback)
    }

    private fun sanitizeDelimiterText(raw: String): String {
        return raw.trim().replace("【", "[").replace("】", "]").replace("|", "")
    }

    private fun wrapTagWithFallback(core: String, fallback: String): String {
        val cleanFallback = fallback.trim().replace("【", "").replace("】", "")
        return if (cleanFallback.isNotEmpty()) "【$core|默认:$cleanFallback】" else "【$core】"
    }

    fun updateApprovedNames(
        context: Context,
        ruleId: String,
        approvedNames: List<String>,
        nameFieldPrefix: String? = null
    ) {
        ensureInitialized(context)
        val cleanedNames = approvedNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        synchronized(rulesLock) {
            val idx = mutableRules.indexOfFirst { it.id == ruleId }
            if (idx >= 0) {
                val old = mutableRules[idx]
                mutableRules[idx] = old.copy(
                    approvedNames = cleanedNames,
                    nameFieldPrefix = nameFieldPrefix?.trim() ?: old.nameFieldPrefix
                )
                persistRulesLocked(context)
            }
        }
    }

    fun parseBatchNames(rawInput: String, existing: List<String> = emptyList()): List<String> {
        val merged = LinkedHashSet<String>()
        existing.map { it.trim() }.filter { it.isNotEmpty() }.forEach(merged::add)
        rawInput
            .split(Regex("[\\s,，、;；/|\\n\\r\\t]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach(merged::add)
        return merged.toList()
    }

    private fun matchesApprovedName(body: String, rule: KeywordRule): Pair<Boolean, String?> {
        val validNames = rule.approvedNames
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .sortedByDescending { it.length }
        if (validNames.isEmpty()) return true to null

        val ignoreCase = !rule.caseSensitive
        val prefix = rule.nameFieldPrefix.trim()

        if (prefix.isEmpty()) {
            val hit = validNames.firstOrNull { person -> body.contains(person, ignoreCase = ignoreCase) }
            return (hit != null) to hit
        }

        var searchFrom = 0
        while (searchFrom < body.length) {
            val idx = findNormalized(body, prefix, searchFrom)
            if (idx < 0) break
            val afterIdx = idx + prefix.length
            val afterRaw = body.substring(afterIdx)
            val cleanedAfter = afterRaw.replaceFirst(NAME_FIELD_CONNECTOR_REGEX, "")
            val stopIdx = cleanedAfter.indexOfFirst { it in CLAUSE_STOP_CHARS || it == '】' || it == ']' || it == '）' || it == ')' }
            val fieldSlice = if (stopIdx >= 0) cleanedAfter.substring(0, stopIdx) else cleanedAfter.take(24)

            val hit = validNames.firstOrNull { person ->
                cleanedAfter.startsWith(person, ignoreCase = ignoreCase) ||
                    fieldSlice.contains(person, ignoreCase = ignoreCase)
            }
            if (hit != null) return true to hit
            searchFrom = afterIdx
        }
        return false to null
    }

    private fun matchesSender(sender: String, scope: SenderScope, list: List<String>): Boolean {
        if (scope == SenderScope.ALL) return true
        val norm = normalizePhone(sender)
        val hit = list.map(::normalizePhone).any { it == norm || (it.length >= 4 && norm.endsWith(it)) }
        return if (scope == SenderScope.WHITELIST) hit else !hit
    }

    private fun matchKeywords(body: String, rule: KeywordRule): String? {
        val text = body.trim()
        if (rule.matchMode == MatchMode.CONTAINS_ALL) {
            val active = rule.keywords.map { it.trim() }.filter { it.isNotEmpty() }
            if (active.isEmpty()) return null
            val allMatched = active.all { kw -> text.contains(kw, ignoreCase = !rule.caseSensitive) }
            return if (allMatched) active.first() else null
        }
        for (kw in rule.keywords) {
            if (kw.isBlank()) continue
            when (rule.matchMode) {
                MatchMode.REGEX -> {
                    val options = if (rule.caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
                    val found = runCatching { Regex(kw, options).find(text)?.value }.getOrNull()
                    if (found != null) return found
                }
                MatchMode.CONTAINS -> if (text.contains(kw, ignoreCase = !rule.caseSensitive)) return kw
                MatchMode.CONTAINS_ALL -> Unit
                MatchMode.EXACT -> if (text.equals(kw, ignoreCase = !rule.caseSensitive)) return kw
                MatchMode.STARTS_WITH -> if (text.startsWith(kw, ignoreCase = !rule.caseSensitive)) return kw
            }
        }
        return null
    }

    private fun isWithinWindow(currentMinutes: Int, start: String, end: String): Boolean {
        val s = parseMinutes(start)
        val e = parseMinutes(end)
        if (s == e) return true
        return if (s < e) currentMinutes in s until e else (currentMinutes >= s || currentMinutes < e)
    }

    private fun parseMinutes(hhmm: String): Int {
        val parts = hhmm.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 0
        val m = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
        return h * 60 + m
    }

    private fun renderTemplate(
        template: String,
        sender: String,
        keyword: String,
        body: String,
        now: Date,
        matchedPerson: String? = null
    ): String {
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(now)

        // 先兼容替换旧版英文花括号变量
        val stage1 = template
            .replace("{sender}", sender)
            .replace("{name}", sender)
            .replace("{keyword}", keyword)
            .replace("{time}", timeFmt)
            .replace("{date}", dateFmt)
            .replace("{message}", body)

        // 再解析通俗中文标签与智能/自定义提取标签（不识别的【签名】原样保留）
        return TAG_REGEX.replace(stage1) { match ->
            val rawInner = match.groupValues[1]
            resolveChineseTag(
                rawInner = rawInner,
                sender = sender,
                keyword = keyword,
                body = body,
                timeFmt = timeFmt,
                dateFmt = dateFmt,
                matchedPerson = matchedPerson
            ) ?: match.value
        }
    }

    /**
     * 返回解析后的字符串；若不是系统标签（例如用户自己写的【店铺通知】短信签名），返回 null 以原样保留。
     */
    private fun resolveChineseTag(
        rawInner: String,
        sender: String,
        keyword: String,
        body: String,
        timeFmt: String,
        dateFmt: String,
        matchedPerson: String? = null
    ): String? {
        val fallbackSplitIdx = rawInner.lastIndexOf("|默认:")
        val expr = if (fallbackSplitIdx >= 0) rawInner.substring(0, fallbackSplitIdx).trim() else rawInner.trim()
        val fallback = if (fallbackSplitIdx >= 0) rawInner.substring(fallbackSplitIdx + 4) else ""

        return when (expr) {
            "触发词", "命中的词" -> keyword
            "认可的姓名", "匹配到的姓名", "发起人姓名" -> matchedPerson ?: fallback
            "对方号码", "发信号码" -> sender
            "原短信全文", "原短信内容" -> body
            "当前时间" -> timeFmt
            "今天日期", "当前日期" -> dateFmt
            "短信里的数字", "提取的数字", "提取的数值" -> extractNthNumber(body, 1) ?: fallback
            "短信里的验证码", "提取的验证码" -> extractVerificationCode(body) ?: fallback
            "短信里的金额", "提取的金额" -> extractAmount(body) ?: fallback
            "短信里的单号", "提取的单号", "提取的编号" -> extractOrderCode(body) ?: fallback
            "短信里的取件码", "提取的取件码" -> extractPickupCode(body) ?: fallback
            "短信里的手机号", "提取的手机号" -> extractPhoneNumber(body) ?: fallback
            else -> {
                if (expr.startsWith("提取:") || expr.startsWith("提取：")) {
                    val spec = expr.substring(3).trim()
                    evaluateCustomExtractionSpec(body, spec) ?: fallback
                } else if (expr.startsWith("正则提取:") || expr.startsWith("正则提取：")) {
                    val pattern = expr.substring(5).trim()
                    val matched = runCatching {
                        val m = Regex(pattern).find(body)
                        if (m != null && m.groupValues.size > 1) m.groupValues[1] else m?.value
                    }.getOrNull()
                    matched ?: fallback
                } else {
                    null
                }
            }
        }
    }

    private fun evaluateCustomExtractionSpec(body: String, spec: String): String? {
        // 1. “A”到“B”之间的X
        BETWEEN_SPEC_REGEX.matchEntire(spec)?.let { m ->
            val pre = m.groupValues[1]
            val suf = m.groupValues[2]
            val typeWord = m.groupValues[3]
            val startIdx = findNormalized(body, pre, 0)
            if (startIdx < 0) return null
            val contentStart = startIdx + pre.length
            val endIdx = findNormalized(body, suf, contentStart)
            if (endIdx < 0) return null
            val slice = body.substring(contentStart, endIdx)
            return extractByTypeWord(slice, typeWord, isBetween = true, fromEnd = false)
        }

        // 2. “A”后面的X
        AFTER_SPEC_REGEX.matchEntire(spec)?.let { m ->
            val pre = m.groupValues[1]
            val typeWord = m.groupValues[2]
            val startIdx = findNormalized(body, pre, 0)
            if (startIdx < 0) return null
            val afterRaw = body.substring(startIdx + pre.length)
            val cleaned = afterRaw.replaceFirst(LEADING_CONNECTOR_REGEX, "")
            return extractByTypeWord(cleaned, typeWord, isBetween = false, fromEnd = false)
        }

        // 3. “B”前面的X
        BEFORE_SPEC_REGEX.matchEntire(spec)?.let { m ->
            val suf = m.groupValues[1]
            val typeWord = m.groupValues[2]
            val endIdx = findNormalized(body, suf, 0)
            if (endIdx <= 0) return null
            val beforeRaw = body.substring(0, endIdx).trimEnd()
            return extractByTypeWord(beforeRaw, typeWord, isBetween = false, fromEnd = true)
        }

        // 4. 第N个数值 / 最后一个数值
        if (spec == "最后一个数值") {
            return extractAllNumbers(body).lastOrNull()
        }
        NTH_NUMBER_SPEC_REGEX.matchEntire(spec)?.let { m ->
            val n = m.groupValues[1].toIntOrNull() ?: return null
            return extractNthNumber(body, n)
        }

        // 5. N位数字 / N位字母数字 / N位纯字母
        FIXED_LEN_SPEC_REGEX.matchEntire(spec)?.let { m ->
            val len = m.groupValues[1].toIntOrNull()?.coerceIn(1, 32) ?: return null
            return when (m.groupValues[2]) {
                "数字", "纯数字" -> Regex("(?<!\\d)\\d{$len}(?!\\d)").find(body)?.value
                "字母数字", "字母+数字" ->
                    Regex("(?<![A-Za-z0-9])[A-Za-z0-9]{$len}(?![A-Za-z0-9])").find(body)?.value
                "纯字母", "字母" ->
                    Regex("(?<![A-Za-z])[A-Za-z]{$len}(?![A-Za-z])").find(body)?.value
                else -> null
            }
        }

        // 6. 短信里的X
        WHOLE_TYPE_SPEC_REGEX.matchEntire(spec)?.let { m ->
            return extractByTypeWord(body, m.groupValues[1], isBetween = false, fromEnd = false)
        }

        return null
    }

    private fun extractByTypeWord(
        slice: String,
        typeWord: String,
        isBetween: Boolean,
        fromEnd: Boolean
    ): String? {
        if (slice.isBlank()) return null
        return when (typeWord) {
            "内容" -> {
                if (isBetween) {
                    slice.trim().takeIf { it.isNotEmpty() }
                } else if (fromEnd) {
                    val lastSplit = slice.indexOfLast { it in CLAUSE_STOP_CHARS || it.isWhitespace() }
                    val seg = if (lastSplit >= 0) slice.substring(lastSplit + 1) else slice
                    seg.trim().takeIf { it.isNotEmpty() }
                } else {
                    val stopIdx = slice.indexOfFirst { it in CLAUSE_STOP_CHARS }
                    val seg = if (stopIdx >= 0) slice.substring(0, stopIdx) else slice
                    seg.trim().takeIf { it.isNotEmpty() }
                }
            }
            "数值" -> {
                val matches = NUMBER_TOKEN_REGEX.findAll(slice).map { it.value.replace(",", "") }.toList()
                if (fromEnd) matches.lastOrNull() else matches.firstOrNull()
            }
            "字母数字" -> {
                val matches = ALPHANUM_TOKEN_REGEX.findAll(slice).map { it.value }.toList()
                if (fromEnd) matches.lastOrNull() else matches.firstOrNull()
            }
            "中文" -> {
                val matches = CHINESE_TOKEN_REGEX.findAll(slice).map { it.value }.toList()
                if (fromEnd) matches.lastOrNull() else matches.firstOrNull()
            }
            "纯字母" -> {
                val matches = LETTERS_TOKEN_REGEX.findAll(slice).map { it.value }.toList()
                if (fromEnd) matches.lastOrNull() else matches.firstOrNull()
            }
            else -> null
        }
    }

    private fun extractAllNumbers(body: String): List<String> {
        return NUMBER_TOKEN_REGEX.findAll(body).map { it.value.replace(",", "") }.toList()
    }

    private fun extractNthNumber(body: String, n: Int): String? {
        if (n <= 0) return null
        return extractAllNumbers(body).getOrNull(n - 1)
    }

    private fun extractVerificationCode(body: String): String? {
        VERIFY_AFTER_REGEX.find(body)?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { return it }
        VERIFY_BEFORE_REGEX.find(body)?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { return it }
        return STANDALONE_CODE_REGEX.find(body)?.value
    }

    private fun extractAmount(body: String): String? {
        AMOUNT_BEFORE_UNIT_REGEX.find(body)?.groupValues?.getOrNull(1)?.replace(",", "")
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        AMOUNT_AFTER_LABEL_REGEX.find(body)?.groupValues?.getOrNull(1)?.replace(",", "")
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        DECIMAL_NUMBER_REGEX.find(body)?.value?.replace(",", "")?.let { return it }
        return extractNthNumber(body, 1)
    }

    private fun extractPickupCode(body: String): String? {
        HYPHEN_PICKUP_REGEX.find(body)?.value?.let { return it }
        PICKUP_AFTER_LABEL_REGEX.find(body)?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { return it }
        return STANDALONE_CODE_REGEX.find(body)?.value
    }

    private fun extractOrderCode(body: String): String? {
        ORDER_AFTER_LABEL_REGEX.find(body)?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { return it }
        MIXED_CODE_REGEX.findAll(body).firstOrNull { candidate ->
            val v = candidate.value
            v.any(Char::isLetter) && v.count(Char::isDigit) >= 2
        }?.value?.let { return it }
        return LONG_DIGITS_REGEX.find(body)?.value
    }

    private fun extractPhoneNumber(body: String): String? {
        MOBILE_IN_TEXT_REGEX.find(body)?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { return it }
        return LANDLINE_IN_TEXT_REGEX.find(body)?.value
    }

    private fun findNormalized(haystack: String, needle: String, startIndex: Int): Int {
        if (needle.isEmpty() || startIndex >= haystack.length) return -1
        val direct = haystack.indexOf(needle, startIndex, ignoreCase = true)
        if (direct >= 0) return direct
        val normHay = normalizePunctuation(haystack)
        val normNeedle = normalizePunctuation(needle)
        return normHay.indexOf(normNeedle, startIndex, ignoreCase = true)
    }

    private fun normalizePunctuation(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            val mapped = when (ch) {
                '（' -> '('
                '）' -> ')'
                '【', '［' -> '['
                '】', '］' -> ']'
                '：' -> ':'
                '，' -> ','
                '；' -> ';'
                '“', '”', '＂' -> '"'
                '‘', '’', '＇' -> '\''
                '！' -> '!'
                '？' -> '?'
                '～' -> '~'
                else -> ch
            }
            sb.append(mapped)
        }
        return sb.toString()
    }

    private val TAG_REGEX = Regex("【([^【】]+)】")
    private val BETWEEN_SPEC_REGEX = Regex("^“(.+?)”到“(.+?)”之间的(内容|数值|字母数字|中文|纯字母)$")
    private val AFTER_SPEC_REGEX = Regex("^“(.+?)”后面的(内容|数值|字母数字|中文|纯字母)$")
    private val BEFORE_SPEC_REGEX = Regex("^“(.+?)”前面的(内容|数值|字母数字|中文|纯字母)$")
    private val NTH_NUMBER_SPEC_REGEX = Regex("^第(\\d+)个数值$")
    private val FIXED_LEN_SPEC_REGEX = Regex("^(\\d+)位(数字|纯数字|字母数字|字母\\+数字|纯字母|字母)$")
    private val WHOLE_TYPE_SPEC_REGEX = Regex("^短信里的(内容|数值|字母数字|中文|纯字母)$")
    private val LEADING_CONNECTOR_REGEX = Regex("^[：:\\s是为#]+")
    private val NAME_FIELD_CONNECTOR_REGEX = Regex("^[：:\\s是为【\\[（(#]+")

    private val CLAUSE_STOP_CHARS = charArrayOf('，', ',', '。', '！', '!', '？', '?', '\n', '\r', '；', ';', '）', ')', '】', ']')

    private val NUMBER_TOKEN_REGEX = Regex("(?<!\\d)\\d+(?:,\\d{3})*(?:\\.\\d+)?(?!\\d)")
    private val DECIMAL_NUMBER_REGEX = Regex("(?<!\\d)\\d+(?:,\\d{3})*\\.\\d+(?!\\d)")
    private val ALPHANUM_TOKEN_REGEX = Regex("[A-Za-z0-9][A-Za-z0-9\\-_]*")
    private val CHINESE_TOKEN_REGEX = Regex("[\\u4e00-\\u9fa5]+")
    private val LETTERS_TOKEN_REGEX = Regex("[A-Za-z]+")

    private val VERIFY_AFTER_REGEX = Regex(
        "(?:验证码|校验码|动态码|确认码|授权码|随机码|提货码|code)[是为：:\\s【\\[(\"']*([A-Za-z0-9]{4,8})",
        RegexOption.IGNORE_CASE
    )
    private val VERIFY_BEFORE_REGEX = Regex(
        "([A-Za-z0-9]{4,8})\\s*(?:是您的|为您的|为)?(?:短信)?(?:验证码|校验码|动态码|确认码)",
        RegexOption.IGNORE_CASE
    )
    private val STANDALONE_CODE_REGEX = Regex("(?<!\\d)\\d{4,8}(?!\\d)")

    private val AMOUNT_BEFORE_UNIT_REGEX = Regex("(\\d+(?:,\\d{3})*(?:\\.\\d+)?)\\s*(?:元|块钱?|RMB|CNY)", RegexOption.IGNORE_CASE)
    private val AMOUNT_AFTER_LABEL_REGEX = Regex(
        "(?:[¥￥]|(?:金额|消费|支付|付款|收款|扣款|充值|余额|总计|合计|价格|报价|费用)[是为：:\\s]*)[¥￥]?\\s*(\\d+(?:,\\d{3})*(?:\\.\\d+)?)"
    )

    private val HYPHEN_PICKUP_REGEX = Regex("(?<![A-Za-z0-9])[A-Za-z0-9]{1,4}(?:-[A-Za-z0-9]{1,6}){1,3}(?![A-Za-z0-9])")
    private val PICKUP_AFTER_LABEL_REGEX = Regex("(?:取件码|提货码|取货码|开箱码|凭码|凭)[是为：:\\s【\\[(\"']*([A-Za-z0-9\\-]{4,14})")

    private val ORDER_AFTER_LABEL_REGEX = Regex(
        "(?:订单编号|订单号|快递单号|运单号|工单号|流水号|单号|编号)[是为：:\\s#]*([A-Za-z0-9\\-_]{4,26})"
    )
    private val MIXED_CODE_REGEX = Regex("(?<![A-Za-z0-9])[A-Za-z0-9]{2,10}[-_]?[A-Za-z0-9]{3,18}(?![A-Za-z0-9])")
    private val LONG_DIGITS_REGEX = Regex("(?<!\\d)\\d{8,22}(?!\\d)")

    private val MOBILE_IN_TEXT_REGEX = Regex("(?:(?:\\+?86|0086)[-\\s]?)?(1[3-9]\\d{9})(?!\\d)")
    private val LANDLINE_IN_TEXT_REGEX = Regex("(?<!\\d)0\\d{2,3}-?\\d{7,8}(?!\\d)")
}
