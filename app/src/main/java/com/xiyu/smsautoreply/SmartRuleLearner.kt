package com.xiyu.smsautoreply

data class LearnedExtractionItem(
    val humanLabel: String,
    val sampleValue: String,
    val tag: String
)

data class LearnedRuleDraft(
    val suggestedName: String,
    val defaultKeywords: List<String>,
    val candidateKeywords: List<String>,
    val matchMode: MatchMode,
    val learnedTemplate: String,
    val extractions: List<LearnedExtractionItem>,
    val renderedPreview: String,
    val detectedNameFieldPrefix: String = "",
    val detectedPersonName: String = ""
) {
    val hasDynamicExtraction: Boolean get() = extractions.isNotEmpty()
}

/**
 * “傻瓜式示范学习引擎”：
 * 用户只需提供一条收到的真实短信 + 自己想回复的一句话（支持写具体值如“同意 839204”，也支持写大白话如“同意 6 位数字”），
 * 自动反推出后续同类短信的识别特征词与动态提取模板。
 */
object SmartRuleLearner {

    private val CHINESE_NUM_MAP = mapOf(
        "一" to 1, "二" to 2, "两" to 2, "三" to 3, "四" to 4,
        "五" to 5, "六" to 6, "七" to 7, "八" to 8, "九" to 9, "十" to 10
    )

    private val FIXED_TECH_WORDS = setOf("4G", "5G", "6G", "WIFI", "APP", "VIP", "SIM", "SMS")

    private val GENERIC_STOP_PHRASES = setOf(
        "尊敬的客户", "尊敬的用户", "亲爱的用户", "亲爱的客户", "您好", "你好",
        "温馨提示", "如非本人操作请忽略", "切勿泄露给他人", "谨防诈骗", "退订回T",
        "拒收请回复R", "详询客服", "感谢您的支持", "感谢使用"
    )

    private val NATURAL_LEN_PATTERN = Regex(
        "(\\d+|[一二两三四五六七八九十])\\s*位\\s*(?:的)?\\s*(纯数字|数字|数值|验证码|确认码|动态码|随机码|校验码|字母数字|字母\\+数字|编号|单号|代码|纯字母|字母)"
    )

    private val NATURAL_BRACKET_PATTERN = Regex(
        "(括号|小括号|中括号|方括号|引号|书名号)(?:里|内|中)的(内容|文字|字|数字|数值|编号)"
    )

    private val NATURAL_NOUN_SHORTHAND_PATTERN = Regex(
        "(?:(?<=^)|(?<=[\\s+:：，,+]))(验证码|校验码|动态码|确认码|随机码|取件码|订单号|工单号|快递单号|运单号|单号|金额)(?=$|[\\s+，,。！!])"
    )

    private val CONCRETE_TOKEN_REGEX = Regex("[A-Za-z0-9]+(?:[.\\-_][A-Za-z0-9]+)*")
    private val EXISTING_TAG_REGEX = Regex("【[^【】]+】")
    private val PERSON_FIELD_REGEX = Regex(
        "(申请人|发起人|提交人|报修人|预订人|预约人|联系人|经办人|负责人|操作人|派单人|客户姓名|员工姓名|姓名)[是为：:\\s【\\[（(]*([\\u4e00-\\u9fa5]{2,4})"
    )
    private val NON_PERSON_WORDS = setOf("您好", "你好", "本人", "客户", "用户", "信息", "通知", "申请", "详情")

    fun learn(sampleSms: String, userReplyInput: String): LearnedRuleDraft {
        val sms = sampleSms.trim()
        val rawReply = userReplyInput.trim()

        val extractions = mutableListOf<LearnedExtractionItem>()
        val usedSampleTokens = mutableListOf<String>()

        // 第一步：识别用户在回复框里直接写的大白话描述（如“同意 6 位数字”、“确认 单号”、“括号里的内容”）
        var workingTemplate = applyNaturalLanguagePatterns(sms, rawReply, extractions)

        // 第二步：对比剩余文本与原短信，自动找出用户从原短信里照抄过来的变动数值/编号/括号文字，并反推最准的提取标签
        if (sms.isNotEmpty() && workingTemplate.isNotEmpty()) {
            workingTemplate = applyConcreteTokenMatching(sms, workingTemplate, extractions, usedSampleTokens)
        }

        // 第三步：检测短信中是否带有固定人员字段（如“申请人：张三”、“发起人：李四”）
        val (detectedField, detectedPerson) = detectPersonField(sms)

        // 第四步：自动从原短信提炼识别同类短信的特征词（过滤变动数字与客套话）
        val tokensToExclude = if (detectedPerson.isNotEmpty()) {
            usedSampleTokens + detectedPerson
        } else {
            usedSampleTokens
        }
        val (defaultKws, candidateKws, suggestedName) = inferTriggerKeywordsAndName(sms, tokensToExclude)

        val matchMode = if (defaultKws.size >= 2) MatchMode.CONTAINS_ALL else MatchMode.CONTAINS
        val preview = if (workingTemplate.isBlank()) {
            ""
        } else {
            RuleEngine.previewReply(
                template = workingTemplate,
                sampleBody = sms,
                matchedKeyword = defaultKws.firstOrNull() ?: "关键词",
                matchedPerson = detectedPerson.ifEmpty { null }
            )
        }

        return LearnedRuleDraft(
            suggestedName = suggestedName,
            defaultKeywords = defaultKws,
            candidateKeywords = candidateKws,
            matchMode = matchMode,
            learnedTemplate = workingTemplate,
            extractions = extractions,
            renderedPreview = preview,
            detectedNameFieldPrefix = detectedField,
            detectedPersonName = detectedPerson
        )
    }

    /**
     * 当用户配置了“认可姓名名单”后，自动将名单中的人名从通用短信特征词里剔除，
     * 防止用张三短信示范生成的规则把“张三”锁死在特征词里导致李四的短信无法命中。
     */
    fun stripNamesFromKeywords(keywords: List<String>, approvedNames: List<String>): List<String> {
        val cleanNames = approvedNames.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanNames.isEmpty()) return keywords
        val result = LinkedHashSet<String>()
        for (kw in keywords) {
            var modified = kw
            for (person in cleanNames) {
                if (modified.equals(person, ignoreCase = true)) {
                    modified = ""
                    break
                } else if (modified.contains(person, ignoreCase = true)) {
                    modified = modified.replace(person, "", ignoreCase = true).trim()
                }
            }
            if (modified.length >= 2) {
                result.add(modified)
            }
        }
        return result.toList()
    }

    private fun detectPersonField(sms: String): Pair<String, String> {
        if (sms.isBlank()) return "" to ""
        val m = PERSON_FIELD_REGEX.find(sms) ?: return "" to ""
        val fieldLabel = m.groupValues[1].trim()
        val person = m.groupValues[2].trim()
        if (person in NON_PERSON_WORDS) return "" to ""
        return fieldLabel to person
    }

    private fun applyNaturalLanguagePatterns(
        sms: String,
        input: String,
        extractions: MutableList<LearnedExtractionItem>
    ): String {
        var result = input

        // 1. “6 位数字”、“四位验证码”、“8位编号”等
        result = NATURAL_LEN_PATTERN.replace(result) { match ->
            val rawNum = match.groupValues[1]
            val len = rawNum.toIntOrNull() ?: CHINESE_NUM_MAP[rawNum] ?: 6
            val rawKind = match.groupValues[2]

            val (tag, label) = when (rawKind) {
                "字母数字", "字母+数字", "编号", "单号", "代码" -> {
                    "【提取:${len}位字母数字】" to "${len}位编号"
                }
                "纯字母", "字母" -> {
                    "【提取:${len}位纯字母】" to "${len}位字母"
                }
                else -> {
                    val digitTag = "【提取:${len}位数字】"
                    val digitVal = if (sms.isNotEmpty()) RuleEngine.previewReply(digitTag, sms) else ""
                    if (digitVal.isEmpty() && sms.isNotEmpty() && rawKind.contains("码")) {
                        val alphaNumTag = "【提取:${len}位字母数字】"
                        val alphaVal = RuleEngine.previewReply(alphaNumTag, sms)
                        if (alphaVal.isNotEmpty()) alphaNumTag to "${len}位验证码" else digitTag to "${len}位数字"
                    } else {
                        digitTag to "${len}位数字"
                    }
                }
            }
            val sampleVal = if (sms.isNotEmpty()) RuleEngine.previewReply(tag, sms) else ""
            extractions.add(LearnedExtractionItem(humanLabel = label, sampleValue = sampleVal, tag = tag))
            tag
        }

        // 2. “括号里的内容”、“引号里的数字”
        result = NATURAL_BRACKET_PATTERN.replace(result) { match ->
            val bracketKind = match.groupValues[1]
            val targetKind = match.groupValues[2]
            val (openCh, closeCh) = when (bracketKind) {
                "中括号", "方括号" -> "[" to "]"
                "引号" -> "“" to "”"
                "书名号" -> "《" to "》"
                else -> "（" to "）"
            }
            val type = when (targetKind) {
                "数字", "数值" -> ExtractTargetType.NUMBER
                "编号" -> ExtractTargetType.ALPHANUM
                else -> ExtractTargetType.ANY
            }
            val tag = RuleEngine.buildPositionalExtractTag(openCh, closeCh, type)
            val sampleVal = if (sms.isNotEmpty()) RuleEngine.previewReply(tag, sms) else ""
            extractions.add(
                LearnedExtractionItem(
                    humanLabel = "${bracketKind}里的${targetKind}",
                    sampleValue = sampleVal,
                    tag = tag
                )
            )
            tag
        }

        // 3. “同意 验证码”、“确认 单号”、“收到 金额”
        result = NATURAL_NOUN_SHORTHAND_PATTERN.replace(result) { match ->
            val noun = match.groupValues[1]
            val (tag, label) = when (noun) {
                "验证码", "校验码", "动态码", "确认码", "随机码" -> "【短信里的验证码】" to "验证码"
                "取件码" -> "【短信里的取件码】" to "取件码"
                "金额" -> "【短信里的金额】" to "金额"
                else -> "【短信里的单号】" to "单号/编号"
            }
            val sampleVal = if (sms.isNotEmpty()) RuleEngine.previewReply(tag, sms) else "示例值"
            // 仅当原短信中确实能抓出该值（或用户尚未填原短信）时才转成动态提取
            if (sms.isEmpty() || sampleVal.isNotEmpty()) {
                extractions.add(LearnedExtractionItem(humanLabel = label, sampleValue = sampleVal, tag = tag))
                tag
            } else {
                match.value
            }
        }

        return result
    }

    private fun applyConcreteTokenMatching(
        sms: String,
        template: String,
        extractions: MutableList<LearnedExtractionItem>,
        usedSampleTokens: MutableList<String>
    ): String {
        // 标记已有【...】标签的区间，避免重复替换标签内部文本
        val protectedRanges = EXISTING_TAG_REGEX.findAll(template).map { it.range }.toList()

        val replacements = mutableListOf< Pair<IntRange, String> >()
        for (match in CONCRETE_TOKEN_REGEX.findAll(template)) {
            if (protectedRanges.any { it.first <= match.range.last && match.range.first <= it.last }) {
                continue
            }
            val tok = match.value
            if (tok.uppercase() in FIXED_TECH_WORDS && template.trim() != tok) continue
            // 纯英文字母（无数字）默认视为固定指令词（如 TD、Y、OK），不作为动态提取，除非带数字
            if (tok.all(Char::isLetter)) continue

            // 检查原短信是否包含这个数值/编号
            if (!sms.contains(tok, ignoreCase = true)) continue

            val inferred = inferBestExtractorForToken(sms, tok)
            if (inferred != null) {
                val (tag, humanLabel) = inferred
                replacements.add(match.range to tag)
                extractions.add(LearnedExtractionItem(humanLabel = humanLabel, sampleValue = tok, tag = tag))
                usedSampleTokens.add(tok)
            }
        }

        if (replacements.isNotEmpty()) {
            val sb = StringBuilder()
            var cursor = 0
            for ((range, tag) in replacements) {
                sb.append(template.substring(cursor, range.first))
                sb.append(tag)
                cursor = range.last + 1
            }
            sb.append(template.substring(cursor))
            return sb.toString()
        }

        // 若没有数字/编号，但用户回复中包含了原短信括号/引号里的特定文字（如姓名、房间名）
        val bracketPairs = listOf('（' to '）', '(' to ')', '“' to '”', '"' to '"', '「' to '」')
        for ((openCh, closeCh) in bracketPairs) {
            val openIdx = sms.indexOf(openCh)
            val closeIdx = if (openIdx >= 0) sms.indexOf(closeCh, openIdx + 1) else -1
            if (openIdx >= 0 && closeIdx > openIdx + 1) {
                val inside = sms.substring(openIdx + 1, closeIdx).trim()
                if (inside.length in 2..12 && template != inside && template.contains(inside)) {
                    val tag = RuleEngine.buildPositionalExtractTag(
                        openCh.toString(),
                        closeCh.toString(),
                        ExtractTargetType.ANY
                    )
                    if (RuleEngine.previewReply(tag, sms) == inside) {
                        extractions.add(
                            LearnedExtractionItem(
                                humanLabel = "“$openCh$closeCh”里的内容",
                                sampleValue = inside,
                                tag = tag
                            )
                        )
                        usedSampleTokens.add(inside)
                        return template.replaceFirst(inside, tag)
                    }
                }
            }
        }

        return template
    }

    /**
     * 为在原短信中真实出现的数值/编号 tok 挑选最稳健的提取标签，并自检确认对原短信提取结果 100% 等于 tok。
     */
    private fun inferBestExtractorForToken(sms: String, tok: String): Pair<String, String>? {
        val candidates = mutableListOf<Pair<String, String>>()
        val (leftAnchor, rightAnchor) = findSurroundingAnchors(sms, tok)

        val isPickupLike = tok.contains('-') && tok.any(Char::isDigit)
        val isMobileLike = tok.matches(Regex("1[3-9]\\d{9}"))
        val isCurrencyLike = tok.contains('.') && isAdjacentToCurrency(sms, tok) || isAdjacentToCurrency(sms, tok)
        val isDecimalNumber = tok.matches(Regex("\\d+\\.\\d+"))
        val isPureDigits = tok.all(Char::isDigit)
        val hasLettersAndDigits = tok.any(Char::isLetter) && tok.any(Char::isDigit)

        if (isPickupLike) {
            candidates.add("【短信里的取件码】" to "取件码")
        }
        if (isMobileLike) {
            candidates.add("【短信里的手机号】" to "手机号")
        }
        if (isCurrencyLike) {
            candidates.add("【短信里的金额】" to "金额数值")
        }

        if (isPureDigits || isDecimalNumber) {
            when {
                isPureDigits && tok.length in 4..8 -> {
                    candidates.add("【提取:${tok.length}位数字】" to "${tok.length}位数字")
                    candidates.add("【短信里的验证码】" to "验证码/确认码")
                    if (leftAnchor != null) {
                        candidates.add(
                            RuleEngine.buildPositionalExtractTag(leftAnchor, "", ExtractTargetType.NUMBER) to
                                "“$leftAnchor”后面的数字"
                        )
                    }
                }
                tok.length >= 9 -> {
                    candidates.add("【短信里的单号】" to "单号/长编号")
                    if (leftAnchor != null) {
                        candidates.add(
                            RuleEngine.buildPositionalExtractTag(leftAnchor, "", ExtractTargetType.NUMBER) to
                                "“$leftAnchor”后面的数字"
                        )
                    }
                    candidates.add("【提取:${tok.length}位数字】" to "${tok.length}位数字")
                }
                else -> {
                    // 1~3 位短数字（如温度、房间、数量），位数下次可能变（98 -> 120），优先按前后提示词定位
                    if (leftAnchor != null && rightAnchor != null) {
                        candidates.add(
                            RuleEngine.buildPositionalExtractTag(leftAnchor, rightAnchor, ExtractTargetType.NUMBER) to
                                "“$leftAnchor”到“$rightAnchor”之间的数值"
                        )
                    }
                    if (leftAnchor != null) {
                        candidates.add(
                            RuleEngine.buildPositionalExtractTag(leftAnchor, "", ExtractTargetType.NUMBER) to
                                "“$leftAnchor”后面的数值"
                        )
                    }
                    if (rightAnchor != null) {
                        candidates.add(
                            RuleEngine.buildPositionalExtractTag("", rightAnchor, ExtractTargetType.NUMBER) to
                                "“$rightAnchor”前面的数值"
                        )
                    }
                    candidates.add("【短信里的数字】" to "短信里的数字")
                }
            }

            // 兜底：第 N 个数值
            for (idx in 1..6) {
                candidates.add(RuleEngine.buildNthNumberExtractTag(idx) to "第 $idx 个数字")
            }
        } else if (hasLettersAndDigits) {
            candidates.add("【短信里的单号】" to "单号/编号")
            if (leftAnchor != null) {
                candidates.add(
                    RuleEngine.buildPositionalExtractTag(leftAnchor, "", ExtractTargetType.ALPHANUM) to
                        "“$leftAnchor”后面的编号"
                )
            }
            if (!tok.contains('-') && !tok.contains('_')) {
                candidates.add("【提取:${tok.length}位字母数字】" to "${tok.length}位编号")
            }
            candidates.add("【提取:短信里的字母数字】" to "字母数字编号")
        } else if (isCurrencyLike) {
            if (leftAnchor != null) {
                candidates.add(
                    RuleEngine.buildPositionalExtractTag(leftAnchor, "", ExtractTargetType.NUMBER) to
                        "“$leftAnchor”后面的数值"
                )
            }
            candidates.add("【短信里的数字】" to "短信里的数值")
        }

        // 逐个在原短信上实测自检，只有提取结果与用户写的 tok 完全一致才采纳！
        for ((tag, label) in candidates) {
            val actual = RuleEngine.previewReply(template = tag, sampleBody = sms)
            if (actual.equals(tok, ignoreCase = true)) {
                return tag to label
            }
        }
        return null
    }

    private fun findSurroundingAnchors(sms: String, tok: String): Pair<String?, String?> {
        val idx = sms.indexOf(tok, ignoreCase = true)
        if (idx < 0) return null to null

        val before = sms.substring(0, idx).trimEnd(' ', ':', '：', '是', '为', '#')
        val leftMatch = Regex("[\\u4e00-\\u9fa5A-Za-z]{1,4}$").find(before)?.value

        val afterStart = idx + tok.length
        val after = if (afterStart < sms.length) sms.substring(afterStart).trimStart(' ') else ""
        val rightMatch = Regex("^[\\u4e00-\\u9fa5%℃°元块号室栋件分秒]{1,3}").find(after)?.value

        return leftMatch to rightMatch
    }

    private fun isAdjacentToCurrency(sms: String, tok: String): Boolean {
        val idx = sms.indexOf(tok, ignoreCase = true)
        if (idx < 0) return false
        val before = sms.substring((idx - 4).coerceAtLeast(0), idx)
        val after = sms.substring((idx + tok.length).coerceAtMost(sms.length), (idx + tok.length + 3).coerceAtMost(sms.length))
        return before.contains('¥') || before.contains('￥') ||
            before.contains("金额") || before.contains("消费") ||
            after.startsWith("元") || after.startsWith("块")
    }

    private fun inferTriggerKeywordsAndName(
        sms: String,
        dynamicTokens: List<String>
    ): Triple<List<String>, List<String>, String> {
        if (sms.isBlank()) {
            return Triple(emptyList(), emptyList(), "自定义自动回复")
        }

        val candidates = LinkedHashSet<String>()

        // 1. 提取短信签名 【...】
        val signature = Regex("【([\\u4e00-\\u9fa5A-Za-z0-9]{2,10})】").find(sms)?.groupValues?.getOrNull(1)
        if (!signature.isNullOrBlank()) {
            candidates.add(signature)
        }

        // 2. 剥离签名、网址、变动编号与数字，拆出稳定的业务短语
        var cleaned = sms
            .replace(Regex("【[^【】]{1,12}】"), " | ")
            .replace(Regex("https?://\\S+"), " | ")
        for (dt in dynamicTokens) {
            if (dt.isNotBlank()) cleaned = cleaned.replace(dt, " | ", ignoreCase = true)
        }
        cleaned = cleaned.replace(Regex("[A-Za-z0-9.\\-_]{3,}"), " | ")
        cleaned = cleaned.replace(Regex("\\d+"), " | ")

        val rawSegments = cleaned
            .split(Regex("[|，,。！？!?；;：:（）()\\[\\]“”\"'、\\s]+"))
            .map { it.trim() }
            .filter { it.length >= 2 && it !in GENERIC_STOP_PHRASES }

        for (seg in rawSegments) {
            val trimmedSeg = seg
                .removePrefix("您正在")
                .removePrefix("您的")
                .removePrefix("请于")
                .removePrefix("请直接")
                .removePrefix("请")
                .removePrefix("分钟内")
                .removeSuffix("即可生效")
                .removeSuffix("完成办理")
                .trim()
            val candidate = when {
                trimmedSeg.length in 2..7 -> trimmedSeg
                trimmedSeg.length > 7 -> trimmedSeg.take(6)
                seg.length in 2..7 -> seg
                else -> ""
            }
            if (candidate.length >= 2 && candidate !in GENERIC_STOP_PHRASES) {
                candidates.add(candidate)
            }
        }

        val allCandidates = candidates.toList().take(8)
        val defaults = when {
            allCandidates.size >= 2 -> allCandidates.take(2)
            allCandidates.size == 1 -> allCandidates
            else -> listOf(sms.take(4).trim()).filter { it.isNotEmpty() }
        }

        val ruleName = when {
            signature != null && defaults.size >= 2 -> "$signature·${defaults[1]}"
            defaults.isNotEmpty() -> "${defaults.first()}·自动回复"
            else -> "智能示范回复"
        }

        return Triple(defaults, allCandidates, ruleName)
    }
}
