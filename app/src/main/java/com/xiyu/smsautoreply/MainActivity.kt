package com.xiyu.smsautoreply

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private var permissionRefreshTick by mutableStateOf(0)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        permissionRefreshTick++
        val canRun = grants[Manifest.permission.RECEIVE_SMS] == true &&
            grants[Manifest.permission.SEND_SMS] == true
        if (canRun) {
            startForegroundKeepAlive()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RuleEngine.ensureInitialized(this)
        if (hasCoreSmsPermissions()) {
            startForegroundKeepAlive()
        }
        requestSmsPermissions()

        setContent {
            MaterialTheme {
                AutoReplyHomeScreen(
                    permissionTick = permissionRefreshTick,
                    onRequestPermissions = ::requestSmsPermissions
                )
            }
        }
    }

    private fun hasCoreSmsPermissions(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.SEND_SMS
            ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestSmsPermissions() {
        val required = mutableListOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CONTACTS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            required += Manifest.permission.POST_NOTIFICATIONS
        }
        permissionLauncher.launch(required.toTypedArray())
    }

    private fun startForegroundKeepAlive() {
        KeepAliveWatchdogWorker.ensurePeriodic(this)
        AutoReplyForegroundService.startKeepAlive(this, source = "主界面启动")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoReplyHomeScreen(
    permissionTick: Int = 0,
    onRequestPermissions: () -> Unit = {}
) {
    val context = LocalContext.current
    var masterEnabled by remember { mutableStateOf(RuleEngine.masterEnabled) }
    var rules by remember { mutableStateOf(RuleEngine.getRules()) }
    var editingRule by remember { mutableStateOf<KeywordRule?>(null) }
    var quickRosterRule by remember { mutableStateOf<KeywordRule?>(null) }
    var showSmartTeach by remember { mutableStateOf(false) }
    var showEditor by remember { mutableStateOf(false) }
    var showTester by remember { mutableStateOf(false) }
    var showKeepAlive by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(false) }
    var showUpdate by remember { mutableStateOf(false) }

    fun refreshRules() {
        rules = RuleEngine.getRules()
        masterEnabled = RuleEngine.masterEnabled
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("息语短信助手") },
                actions = {
                    TextButton(onClick = { showTester = true }) {
                        Text("试一试")
                    }
                    TextButton(onClick = {
                        editingRule = null
                        showEditor = true
                    }) {
                        Text("高级新建")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 傻瓜式主入口卡片
            ElevatedCard(
                onClick = { showSmartTeach = true },
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "傻瓜式添加：选一条短信，教我怎么回",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = "点选收到的真短信，直接写出你想回的话（如“同意 839204”或“同意 6 位数字”），还能在同条规则里批量添加认可的姓名名单！",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Button(
                        onClick = { showSmartTeach = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("点此开始示范一条短信")
                    }
                }
            }

            // 总开关卡片
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("自动回复总开关", style = MaterialTheme.typography.titleSmall)
                        val activeCount = rules.count { it.enabled }
                        Text(
                            text = "已开启 $activeCount / ${rules.size} 条规则（点卡片可修改）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = masterEnabled,
                        onCheckedChange = {
                            masterEnabled = it
                            RuleEngine.setMasterEnabled(context, it)
                        }
                    )
                }
            }

            // 快捷工具栏：保活体检 / 运行日志 / 手动检查更新
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = { showKeepAlive = true },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                ) {
                    Text("保活体检", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                FilledTonalButton(
                    onClick = { showLogs = true },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                ) {
                    Text("运行日志", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                FilledTonalButton(
                    onClick = { showUpdate = true },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                ) {
                    Text("检查更新", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
            }

            if (rules.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text("还没有规则，点击上方「点此开始示范一条短信」即可")
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(rules, key = { it.id }) { rule ->
                        RuleCard(
                            rule = rule,
                            onToggle = { enabled ->
                                RuleEngine.toggleRule(context, rule.id, enabled)
                                refreshRules()
                            },
                            onManageRoster = {
                                quickRosterRule = rule
                            },
                            onClick = {
                                editingRule = rule
                                showEditor = true
                            }
                        )
                    }
                }
            }
        }
    }

    if (showSmartTeach) {
        SmartTeachDialog(
            permissionTick = permissionTick,
            onRequestPermissions = onRequestPermissions,
            onDismiss = { showSmartTeach = false },
            onSaveLearnedRule = { newRule, replyNowSender, replyNowText, replyNowSubId ->
                RuleEngine.saveRule(context, newRule)
                if (!RuleEngine.masterEnabled) {
                    RuleEngine.setMasterEnabled(context, true)
                }
                refreshRules()
                if (!replyNowSender.isNullOrBlank() && !replyNowText.isNullOrBlank()) {
                    val sendRes = SmsHelper.sendSms(context, replyNowSender, replyNowText, replyNowSubId)
                    if (sendRes.isSuccess) {
                        Toast.makeText(
                            context,
                            "已向 $replyNowSender 回复「$replyNowText」，并开启后续自动回复！",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        Toast.makeText(
                            context,
                            "规则已保存，但即时发送失败：${sendRes.exceptionOrNull()?.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    Toast.makeText(context, "已记住该回复规律并开启自动回复！", Toast.LENGTH_SHORT).show()
                }
                showSmartTeach = false
            },
            onSwitchToAdvanced = { draftRule ->
                showSmartTeach = false
                editingRule = draftRule
                showEditor = true
            }
        )
    }

    if (showEditor) {
        RuleEditorDialog(
            initialRule = editingRule,
            onDismiss = { showEditor = false },
            onSave = { saved ->
                RuleEngine.saveRule(context, saved)
                refreshRules()
                showEditor = false
            },
            onDelete = editingRule?.let { target ->
                {
                    RuleEngine.deleteRule(context, target.id)
                    refreshRules()
                    showEditor = false
                }
            }
        )
    }

    if (quickRosterRule != null) {
        QuickManageNamesDialog(
            rule = quickRosterRule!!,
            onDismiss = { quickRosterRule = null },
            onSaveRoster = { updatedNames, updatedPrefix ->
                val target = quickRosterRule!!
                val cleanedKeywords = SmartRuleLearner.stripNamesFromKeywords(target.keywords, updatedNames)
                    .ifEmpty { target.keywords }
                RuleEngine.saveRule(
                    context,
                    target.copy(
                        keywords = cleanedKeywords,
                        approvedNames = updatedNames,
                        nameFieldPrefix = updatedPrefix
                    )
                )
                refreshRules()
                quickRosterRule = null
                Toast.makeText(
                    context,
                    if (updatedNames.isEmpty()) "已取消姓名限制（对所有人回复）"
                    else "已更新认可名单（共 ${updatedNames.size} 人）",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
    }

    if (showTester) {
        TestMatchDialog(onDismiss = { showTester = false })
    }

    if (showKeepAlive) {
        KeepAliveCheckDialog(
            permissionTick = permissionTick,
            onRequestPermissions = onRequestPermissions,
            onDismiss = { showKeepAlive = false }
        )
    }

    if (showLogs) {
        ExecutionLogDialog(onDismiss = { showLogs = false })
    }

    if (showUpdate) {
        UpdateCheckDialog(onDismiss = { showUpdate = false })
    }
}

/**
 * 通用的“认可人员姓名名单”批量录入与管理组件：
 * 支持空格、逗号、顿号、分号或换行一次性粘贴/添加几十个名字，并自动展开标签展示。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ApprovedNamesEditorSection(
    approvedNames: List<String>,
    onNamesChange: (List<String>) -> Unit,
    pendingBatchInput: String,
    onPendingBatchInputChange: (String) -> Unit,
    nameFieldPrefix: String,
    onNameFieldPrefixChange: (String) -> Unit,
    detectedPersonName: String = "",
    detectedFieldPrefix: String = ""
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "留空代表不限人员；添加名字后，只有当短信里出现这些认可姓名之一时才自动回复（可在这一条规则里一次加很多人）。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (detectedPersonName.isNotBlank() && detectedPersonName !in approvedNames) {
            SuggestionChip(
                onClick = {
                    onNamesChange(RuleEngine.parseBatchNames(detectedPersonName, approvedNames))
                },
                label = { Text("+ 把本条短信里的「$detectedPersonName」加入认可名单") }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = pendingBatchInput,
                onValueChange = onPendingBatchInputChange,
                label = { Text("输入或粘贴多个姓名（空格/逗号/顿号/换行隔开）") },
                placeholder = { Text("例如：张三 李四 王五 赵六") },
                minLines = 1,
                maxLines = 4,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                onClick = {
                    if (pendingBatchInput.isNotBlank()) {
                        onNamesChange(RuleEngine.parseBatchNames(pendingBatchInput, approvedNames))
                        onPendingBatchInputChange("")
                    }
                }
            ) {
                Text("添加")
            }
        }

        if (approvedNames.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "已认可名单（共 ${approvedNames.size} 人，点名字可移除）：",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(
                    onClick = { onNamesChange(emptyList()) },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                ) {
                    Text("清空名单")
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                approvedNames.forEach { person ->
                    InputChip(
                        selected = true,
                        onClick = { onNamesChange(approvedNames - person) },
                        label = { Text("$person ×") }
                    )
                }
            }

            OutlinedTextField(
                value = nameFieldPrefix,
                onValueChange = onNameFieldPrefixChange,
                label = { Text("姓名所在的固定字段名（选填，不填则任意位置出现都认）") },
                placeholder = { Text("例如：申请人、发起人、提交人（留空最稳妥）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            val fieldSuggestions = buildList {
                add("" to "不限位置（推荐）")
                if (detectedFieldPrefix.isNotBlank()) {
                    add(detectedFieldPrefix to "填“$detectedFieldPrefix”")
                }
                for (preset in listOf("申请人", "发起人", "提交人", "姓名")) {
                    if (preset != detectedFieldPrefix) {
                        add(preset to "填“$preset”")
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                fieldSuggestions.forEach { (valText, labelText) ->
                    FilterChip(
                        selected = nameFieldPrefix.trim() == valText,
                        onClick = { onNameFieldPrefixChange(valText) },
                        label = { Text(labelText) }
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickManageNamesDialog(
    rule: KeywordRule,
    onDismiss: () -> Unit,
    onSaveRoster: (approvedNames: List<String>, nameFieldPrefix: String) -> Unit
) {
    var names by remember(rule) { mutableStateOf(rule.approvedNames) }
    var pendingInput by remember { mutableStateOf("") }
    var fieldPrefix by remember(rule) { mutableStateOf(rule.nameFieldPrefix) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("管理「${rule.name}」认可姓名名单") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ApprovedNamesEditorSection(
                    approvedNames = names,
                    onNamesChange = { names = it },
                    pendingBatchInput = pendingInput,
                    onPendingBatchInputChange = { pendingInput = it },
                    nameFieldPrefix = fieldPrefix,
                    onNameFieldPrefixChange = { fieldPrefix = it }
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val finalNames = if (pendingInput.isNotBlank()) {
                    RuleEngine.parseBatchNames(pendingInput, names)
                } else {
                    names
                }
                onSaveRoster(finalNames, fieldPrefix.trim())
            }) {
                Text("保存名单")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SmartTeachDialog(
    permissionTick: Int,
    onRequestPermissions: () -> Unit,
    onDismiss: () -> Unit,
    onSaveLearnedRule: (rule: KeywordRule, replyNowSender: String?, replyNowText: String?, replyNowSubId: Int) -> Unit,
    onSwitchToAdvanced: (draftRule: KeywordRule) -> Unit
) {
    val context = LocalContext.current
    var reloadNonce by remember { mutableStateOf(0) }
    val recentSmsList = remember(permissionTick, reloadNonce) {
        SmsHelper.loadRecentIncomingSms(context, limit = 25)
    }
    var showAllRecent by remember { mutableStateOf(false) }

    var selectedSender by remember { mutableStateOf("") }
    var selectedSubId by remember { mutableStateOf(-1) }
    var sampleSms by remember { mutableStateOf("") }
    var userReply by remember { mutableStateOf("") }
    var approvedNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var pendingNamesInput by remember { mutableStateOf("") }
    var nameFieldPrefix by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val draft = remember(sampleSms, userReply) {
        SmartRuleLearner.learn(sampleSms = sampleSms, userReplyInput = userReply)
    }

    val effectiveApprovedNames = remember(approvedNames, pendingNamesInput) {
        if (pendingNamesInput.isNotBlank()) {
            RuleEngine.parseBatchNames(pendingNamesInput, approvedNames)
        } else {
            approvedNames
        }
    }

    var chosenKeywords by remember(draft.defaultKeywords) {
        mutableStateOf(draft.defaultKeywords)
    }

    val sanitizedChosenKeywords = remember(chosenKeywords, effectiveApprovedNames, draft.defaultKeywords) {
        val stripped = SmartRuleLearner.stripNamesFromKeywords(chosenKeywords, effectiveApprovedNames)
        if (stripped.isNotEmpty()) stripped
        else SmartRuleLearner.stripNamesFromKeywords(draft.candidateKeywords, effectiveApprovedNames).take(2)
            .ifEmpty { chosenKeywords }
    }

    fun buildFinalRule(): KeywordRule? {
        val activeKws = sanitizedChosenKeywords.filter { it.isNotBlank() }.ifEmpty { draft.defaultKeywords }
        return when {
            sampleSms.isBlank() -> {
                errorMsg = "请先在第一步点选或粘贴一条收到的短信"
                null
            }
            userReply.isBlank() -> {
                errorMsg = "请在第二步写出你想怎么回复这条短信"
                null
            }
            activeKws.isEmpty() -> {
                errorMsg = "未能识别短信特征词，请至少勾选一个词语"
                null
            }
            else -> {
                val mode = if (activeKws.size >= 2) MatchMode.CONTAINS_ALL else MatchMode.CONTAINS
                KeywordRule(
                    id = "",
                    name = draft.suggestedName,
                    enabled = true,
                    priority = 0,
                    keywords = activeKws,
                    matchMode = mode,
                    caseSensitive = false,
                    replyTemplate = draft.learnedTemplate,
                    approvedNames = effectiveApprovedNames,
                    nameFieldPrefix = if (effectiveApprovedNames.isEmpty()) "" else nameFieldPrefix.trim(),
                    cooldownMinutes = if (draft.hasDynamicExtraction || effectiveApprovedNames.isNotEmpty()) 0 else 5,
                    delaySeconds = 1
                )
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("示范一条短信就学会") },
                    navigationIcon = {
                        TextButton(onClick = onDismiss) {
                            Text("关闭")
                        }
                    },
                    actions = {
                        if (sampleSms.isNotBlank() && userReply.isNotBlank()) {
                            TextButton(onClick = {
                                buildFinalRule()?.let(onSwitchToAdvanced)
                            }) {
                                Text("高级微调")
                            }
                        }
                    }
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (errorMsg != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = errorMsg!!,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                // 第一步：选一条真短信
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "第一步：选一条刚收到的短信",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            TextButton(
                                onClick = {
                                    onRequestPermissions()
                                    reloadNonce++
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("刷新收件箱")
                            }
                        }

                        if (recentSmsList.isNotEmpty()) {
                            val displayed = if (showAllRecent) recentSmsList else recentSmsList.take(3)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                displayed.forEach { item ->
                                    val isSelected = sampleSms == item.body && selectedSender == item.sender
                                    OutlinedCard(
                                        onClick = {
                                            selectedSender = item.sender
                                            selectedSubId = item.subId
                                            sampleSms = item.body
                                            errorMsg = null
                                        },
                                        colors = CardDefaults.outlinedCardColors(
                                            containerColor = if (isSelected) {
                                                MaterialTheme.colorScheme.secondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.surface
                                            }
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text(
                                                    text = "来自：${item.sender}",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                Text(
                                                    text = formatRecentTime(item.timestampMs),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = item.body,
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                if (recentSmsList.size > 3) {
                                    TextButton(
                                        onClick = { showAllRecent = !showAllRecent },
                                        modifier = Modifier.align(Alignment.End)
                                    ) {
                                        Text(
                                            if (showAllRecent) "收起短信列表"
                                            else "展开更多最近短信（共 ${recentSmsList.size} 条）"
                                        )
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = "暂未读到手机收件箱短信（可直接复制短信粘贴在下方，或点右上“刷新收件箱”授权）：",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        OutlinedTextField(
                            value = sampleSms,
                            onValueChange = {
                                sampleSms = it
                                selectedSender = ""
                                errorMsg = null
                            },
                            label = {
                                Text(
                                    if (selectedSender.isNotBlank()) "已选 $selectedSender 的短信原文"
                                    else "或者直接把收到的短信粘贴在这里"
                                )
                            },
                            placeholder = {
                                Text("例如：【工单审批】申请人：张三 提交了申请，确认码 839204，请回复 同意839204。")
                            },
                            minLines = 2,
                            maxLines = 5,
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (sampleSms.isBlank()) {
                            SuggestionChip(
                                onClick = {
                                    selectedSender = ""
                                    sampleSms = "【工单审批】申请人：张三 发起了用车申请，随机码 839204，请于10分钟内回复 同意839204 完成审批。"
                                    userReply = "同意 839204"
                                    approvedNames = listOf("张三", "李四", "王五")
                                },
                                label = { Text("点此填入“多人姓名审批+6位数字”示例体验") }
                            )
                        }
                    }
                }

                // 第二步：写你想回的话
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "第二步：针对上面这条短信，你想怎么回？",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "• 可照抄本条里的真数字：例如 同意 839204 或 接单GD2098\n• 也可直接写大白话样式：例如 同意 6 位数字 或 确认 单号",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        OutlinedTextField(
                            value = userReply,
                            onValueChange = {
                                userReply = it
                                errorMsg = null
                            },
                            label = { Text("直接写出你想回复的内容") },
                            placeholder = { Text("例如：同意 839204  或  同意 6 位数字") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // 第三步（选填）：认可人员姓名名单（同一规则批量加多人）
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "第三步（选填）：只对认可姓名的人回复",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        ApprovedNamesEditorSection(
                            approvedNames = approvedNames,
                            onNamesChange = { approvedNames = it },
                            pendingBatchInput = pendingNamesInput,
                            onPendingBatchInputChange = { pendingNamesInput = it },
                            nameFieldPrefix = nameFieldPrefix,
                            onNameFieldPrefixChange = { nameFieldPrefix = it },
                            detectedPersonName = draft.detectedPersonName,
                            detectedFieldPrefix = draft.detectedNameFieldPrefix
                        )
                    }
                }

                // 自动识别结果与一键确认卡片
                if (sampleSms.isNotBlank() && userReply.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "助手已自动领会您的意思：",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )

                            val visibleCandidates = remember(draft.candidateKeywords, effectiveApprovedNames) {
                                SmartRuleLearner.stripNamesFromKeywords(draft.candidateKeywords, effectiveApprovedNames)
                                    .ifEmpty { draft.candidateKeywords }
                            }

                            Text(
                                text = if (sanitizedChosenKeywords.size >= 2) {
                                    "1. 短信类型特征（同时包含以下词时识别为此类短信，可点选增减）："
                                } else {
                                    "1. 短信类型特征（包含以下词时识别为此类短信，可点选增减）："
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            if (visibleCandidates.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    visibleCandidates.forEach { kw ->
                                        val isPicked = kw in sanitizedChosenKeywords
                                        FilterChip(
                                            selected = isPicked,
                                            onClick = {
                                                chosenKeywords = if (isPicked) {
                                                    if (sanitizedChosenKeywords.size > 1) sanitizedChosenKeywords - kw
                                                    else sanitizedChosenKeywords
                                                } else {
                                                    sanitizedChosenKeywords + kw
                                                }
                                            },
                                            label = { Text(if (isPicked) "✓ $kw" else "+ $kw") }
                                        )
                                    }
                                }
                            }

                            val rosterSummary = if (effectiveApprovedNames.isEmpty()) {
                                "不限人员（任何人的此类短信都会回复）"
                            } else {
                                val previewNames = effectiveApprovedNames.take(5).joinToString("、")
                                val more = if (effectiveApprovedNames.size > 5) " 等 ${effectiveApprovedNames.size} 人" else "（共 ${effectiveApprovedNames.size} 人）"
                                val prefixHint = if (nameFieldPrefix.isNotBlank()) "，且位于“${nameFieldPrefix.trim()}”字段后" else ""
                                "仅当短信内出现认可姓名：$previewNames$more$prefixHint 时才回复；其他人发来一律不回"
                            }
                            Text(
                                text = "2. 人员范围：$rosterSummary",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )

                            val extractDesc = if (draft.hasDynamicExtraction) {
                                draft.extractions.joinToString("；") { item ->
                                    if (item.sampleValue.isNotBlank()) {
                                        "自动抓取短信里的「${item.humanLabel}」（本条抓出：${item.sampleValue}）"
                                    } else {
                                        "自动抓取短信里的「${item.humanLabel}」（本条短信中暂未找到对应内容）"
                                    }
                                }
                            } else {
                                "按固定文字直接回复（无需抓取变动数字）"
                            }
                            Text(
                                text = "3. 回复提取：$extractDesc",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )

                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(
                                        text = "针对上面这条短信，实际会发出：",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = draft.renderedPreview,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }

                            val canReplyImmediately =
                                selectedSender.isNotBlank() &&
                                    selectedSender != "未知号码" &&
                                    draft.renderedPreview.isNotBlank()

                            if (canReplyImmediately) {
                                Button(
                                    onClick = {
                                        buildFinalRule()?.let { rule ->
                                            onSaveLearnedRule(rule, selectedSender, draft.renderedPreview, selectedSubId)
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("现在就回这条（发给 $selectedSender），并记住以后自动回")
                                }
                                OutlinedButton(
                                    onClick = {
                                        buildFinalRule()?.let { rule ->
                                            onSaveLearnedRule(rule, null, null, -1)
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("只记住规律（这条不发，以后收到再自动回）")
                                }
                            } else {
                                Button(
                                    onClick = {
                                        buildFinalRule()?.let { rule ->
                                            onSaveLearnedRule(rule, null, null, -1)
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("保存并开启自动回复")
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

private fun formatRecentTime(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    return runCatching {
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))
    }.getOrDefault("")
}

@Composable
private fun RuleCard(
    rule: KeywordRule,
    onToggle: (Boolean) -> Unit,
    onManageRoster: () -> Unit,
    onClick: () -> Unit
) {
    val (triggerPrefix, joiner) = when (rule.matchMode) {
        MatchMode.CONTAINS -> "当短信包含：" to " 或 "
        MatchMode.CONTAINS_ALL -> "当短信同时包含：" to " + "
        MatchMode.EXACT -> "当短信完全是：" to " 或 "
        MatchMode.STARTS_WITH -> "当短信开头是：" to " 或 "
        MatchMode.REGEX -> "按高级规则匹配：" to " / "
    }
    val cooldownDesc = if (rule.cooldownMinutes > 0) {
        "同一号码 ${rule.cooldownMinutes} 分钟内只回一次"
    } else {
        "每次收到同类新短信都回复"
    }
    val delayDesc = if (rule.delaySeconds > 0) {
        "停顿 ${rule.delaySeconds} 秒后发送"
    } else {
        "收到立即发送"
    }

    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = rule.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = rule.matchMode.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Switch(
                    checked = rule.enabled,
                    onCheckedChange = onToggle
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "$triggerPrefix${rule.keywords.joinToString(joiner)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (rule.approvedNames.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                val namesPreview = rule.approvedNames.take(6).joinToString("、")
                val moreSuffix = if (rule.approvedNames.size > 6) " 等 ${rule.approvedNames.size} 人" else "（共 ${rule.approvedNames.size} 人）"
                val prefixLabel = if (rule.nameFieldPrefix.isNotBlank()) "[${rule.nameFieldPrefix}] " else ""
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "仅限认可姓名：$prefixLabel$namesPreview$moreSuffix",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "自动回复：${RuleEngine.humanizeTemplate(rule.replyTemplate)}",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$cooldownDesc · $delayDesc",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onManageRoster,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text(
                        text = if (rule.approvedNames.isEmpty()) "+ 添加认可姓名"
                        else "管理名单(${rule.approvedNames.size})",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}

private data class QuickTemplatePreset(
    val title: String,
    val suggestedName: String,
    val suggestedKeywords: String,
    val replyText: String
)

private val QUICK_PRESETS = listOf(
    QuickTemplatePreset(
        title = "同意+6位数字",
        suggestedName = "同意6位确认码",
        suggestedKeywords = "确认, 回复",
        replyText = "同意 【提取:6位数字】"
    ),
    QuickTemplatePreset(
        title = "快递放代收点",
        suggestedName = "快递放代收点",
        suggestedKeywords = "快递, 包裹, 驿站, 外卖",
        replyText = "你好，我现在不太方便拿，麻烦帮我把【触发词】放在门卫或快递柜，非常感谢！"
    ),
    QuickTemplatePreset(
        title = "忙线稍后回",
        suggestedName = "忙线稍后回电",
        suggestedKeywords = "在哪, 到了吗, 回电话, 有空吗",
        replyText = "你好，我现在正在忙（【当前时间】），看到您的短信了，稍后给您回过去。"
    ),
    QuickTemplatePreset(
        title = "提取单号回执",
        suggestedName = "单号自动确认",
        suggestedKeywords = "订单, 单号, 工单, 运单",
        replyText = "您好，您发来的单号【短信里的单号】已收到，我核对好进度后第一时间回复您。"
    ),
    QuickTemplatePreset(
        title = "提取金额确认",
        suggestedName = "金额核对回执",
        suggestedKeywords = "付款, 转账, 金额, 账单",
        replyText = "已收到金额【短信里的金额】元的相关信息（【当前时间】），稍后为您确认。"
    )
)

private val SMART_EXTRACTION_CHIPS = listOf(
    "+ 提取数字/数值" to "【短信里的数字】",
    "+ 提取验证码" to "【短信里的验证码】",
    "+ 提取金额" to "【短信里的金额】",
    "+ 提取单号/编号" to "【短信里的单号】",
    "+ 提取取件码" to "【短信里的取件码】",
    "+ 提取手机号" to "【短信里的手机号】"
)

private val BASIC_INFO_CHIPS = listOf(
    "+ 认可的姓名" to "【认可的姓名】",
    "+ 命中的词" to "【触发词】",
    "+ 当前时间" to "【当前时间】",
    "+ 今天日期" to "【今天日期】",
    "+ 对方号码" to "【对方号码】",
    "+ 原短信全文" to "【原短信全文】"
)

private fun insertTokenAtCursor(current: TextFieldValue, token: String): TextFieldValue {
    val text = current.text
    val start = current.selection.min.coerceIn(0, text.length)
    val end = current.selection.max.coerceIn(0, text.length)
    val updated = text.substring(0, start) + token + text.substring(end)
    val newCursor = start + token.length
    return TextFieldValue(text = updated, selection = TextRange(newCursor))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleEditorDialog(
    initialRule: KeywordRule?,
    onDismiss: () -> Unit,
    onSave: (KeywordRule) -> Unit,
    onDelete: (() -> Unit)?
) {
    val initialReply = remember(initialRule) {
        RuleEngine.humanizeTemplate(initialRule?.replyTemplate ?: "")
    }
    var name by remember { mutableStateOf(initialRule?.name ?: "") }
    var keywordsText by remember {
        mutableStateOf(initialRule?.keywords?.joinToString("，") ?: "")
    }
    var matchMode by remember { mutableStateOf(initialRule?.matchMode ?: MatchMode.CONTAINS) }
    var approvedNames by remember { mutableStateOf(initialRule?.approvedNames ?: emptyList()) }
    var pendingNamesInput by remember { mutableStateOf("") }
    var nameFieldPrefix by remember { mutableStateOf(initialRule?.nameFieldPrefix ?: "") }
    var replyField by remember {
        mutableStateOf(TextFieldValue(text = initialReply, selection = TextRange(initialReply.length)))
    }
    var cooldownText by remember { mutableStateOf((initialRule?.cooldownMinutes ?: 0).toString()) }
    var delayText by remember { mutableStateOf((initialRule?.delaySeconds ?: 1).toString()) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showCustomExtractor by remember { mutableStateOf(false) }

    val parsedKeywords = remember(keywordsText) {
        keywordsText.split(',', '，', '\n', '、')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    val effectiveApprovedNames = remember(approvedNames, pendingNamesInput) {
        if (pendingNamesInput.isNotBlank()) {
            RuleEngine.parseBatchNames(pendingNamesInput, approvedNames)
        } else {
            approvedNames
        }
    }

    var sampleSms by remember {
        val firstKw = initialRule?.keywords?.firstOrNull() ?: "工单审批"
        val firstPerson = initialRule?.approvedNames?.firstOrNull() ?: "张三"
        mutableStateOf("【$firstKw】申请人：$firstPerson 提交了单号SF882910，金额198.5元，随机码839204")
    }

    val livePreview = remember(replyField.text, sampleSms, parsedKeywords, effectiveApprovedNames) {
        if (replyField.text.isBlank()) ""
        else RuleEngine.previewReply(
            template = replyField.text,
            sampleBody = sampleSms,
            matchedKeyword = parsedKeywords.firstOrNull() ?: "快递",
            matchedPerson = effectiveApprovedNames.firstOrNull { sampleSms.contains(it) }
                ?: effectiveApprovedNames.firstOrNull()
        )
    }

    fun trySave() {
        val finalKws = SmartRuleLearner.stripNamesFromKeywords(parsedKeywords, effectiveApprovedNames)
            .ifEmpty { parsedKeywords }
        when {
            name.isBlank() -> errorMsg = "请先给这条规则起个名字（例如：工单审批自动回）"
            finalKws.isEmpty() -> errorMsg = "请填写至少一个触发词"
            replyField.text.isBlank() -> errorMsg = "请填写要回复给对方的短信内容"
            else -> {
                val base = initialRule ?: KeywordRule(
                    id = "",
                    name = "",
                    enabled = true,
                    priority = 0,
                    keywords = emptyList(),
                    matchMode = matchMode,
                    caseSensitive = false,
                    replyTemplate = ""
                )
                onSave(
                    base.copy(
                        name = name.trim(),
                        enabled = initialRule?.enabled ?: true,
                        keywords = finalKws,
                        matchMode = matchMode,
                        replyTemplate = replyField.text,
                        approvedNames = effectiveApprovedNames,
                        nameFieldPrefix = if (effectiveApprovedNames.isEmpty()) "" else nameFieldPrefix.trim(),
                        cooldownMinutes = cooldownText.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                        delaySeconds = delayText.toIntOrNull()?.coerceAtLeast(0) ?: 1
                    )
                )
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (initialRule == null || initialRule.id.isBlank()) "高级新建回复" else "修改自动回复") },
                    navigationIcon = {
                        TextButton(onClick = onDismiss) {
                            Text("取消")
                        }
                    },
                    actions = {
                        Button(
                            onClick = ::trySave,
                            modifier = Modifier.padding(end = 8.dp)
                        ) {
                            Text("保存")
                        }
                    }
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (errorMsg != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = errorMsg!!,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "1. 收到什么类型的短信时触发？",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )

                        OutlinedTextField(
                            value = name,
                            onValueChange = {
                                name = it
                                errorMsg = null
                            },
                            label = { Text("给规则起个名字") },
                            placeholder = { Text("例如：认可人员审批自动回") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = keywordsText,
                            onValueChange = {
                                keywordsText = it
                                errorMsg = null
                            },
                            label = { Text("短信类型特征词（多个词用逗号隔开）") },
                            placeholder = { Text("例如：工单审批，回复") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        Text(
                            text = "怎么算命中该类短信？",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            MatchMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = matchMode == mode,
                                    onClick = { matchMode = mode },
                                    label = { Text(mode.label) }
                                )
                            }
                        }
                        Text(
                            text = matchMode.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "2. 只对认可姓名的人回复（选填，可一次加多人）",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        ApprovedNamesEditorSection(
                            approvedNames = approvedNames,
                            onNamesChange = { approvedNames = it },
                            pendingBatchInput = pendingNamesInput,
                            onPendingBatchInputChange = { pendingNamesInput = it },
                            nameFieldPrefix = nameFieldPrefix,
                            onNameFieldPrefixChange = { nameFieldPrefix = it }
                        )
                    }
                }

                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "3. 要怎么回复对方？",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )

                        Text(
                            text = "快捷套用常用话术：",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            QUICK_PRESETS.forEach { preset ->
                                SuggestionChip(
                                    onClick = {
                                        if (name.isBlank()) name = preset.suggestedName
                                        if (keywordsText.isBlank()) keywordsText = preset.suggestedKeywords
                                        replyField = TextFieldValue(
                                            text = preset.replyText,
                                            selection = TextRange(preset.replyText.length)
                                        )
                                        errorMsg = null
                                    },
                                    label = { Text(preset.title) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = replyField,
                            onValueChange = {
                                replyField = it
                                errorMsg = null
                            },
                            label = { Text("回复给对方的短信内容") },
                            placeholder = {
                                Text("直接写话术；点下面按钮可自动把对方短信里的数字、单号或认可姓名填进来")
                            },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Text(
                            text = "点击自动抓取对方短信里的数值或编号（插入到光标处）：",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SMART_EXTRACTION_CHIPS.forEach { (btnLabel, token) ->
                                AssistChip(
                                    onClick = {
                                        replyField = insertTokenAtCursor(replyField, token)
                                        errorMsg = null
                                    },
                                    label = { Text(btnLabel) }
                                )
                            }
                        }

                        FilledTonalButton(
                            onClick = { showCustomExtractor = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("精准提取特定位置的数值或文字（按前后字词 / 位数抓取）")
                        }

                        Text(
                            text = "点击插入认可姓名、时间或来信信息：",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            BASIC_INFO_CHIPS.forEach { (btnLabel, token) ->
                                AssistChip(
                                    onClick = {
                                        replyField = insertTokenAtCursor(replyField, token)
                                        errorMsg = null
                                    },
                                    label = { Text(btnLabel) }
                                )
                            }
                        }

                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "实际回复效果预览（可改下面这句测试来信体验提取效果）",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                OutlinedTextField(
                                    value = sampleSms,
                                    onValueChange = { sampleSms = it },
                                    label = { Text("假如对方发来这句短信") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = if (livePreview.isBlank()) {
                                        "对方将收到：（请先在上方填写回复内容）"
                                    } else {
                                        "对方将收到：$livePreview"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }
                }

                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "4. 发送贴心设置",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedTextField(
                                value = cooldownText,
                                onValueChange = { cooldownText = it.filter(Char::isDigit) },
                                label = { Text("防重复回复间隔(分钟)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = delayText,
                                onValueChange = { delayText = it.filter(Char::isDigit) },
                                label = { Text("停顿几秒再发(秒)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = "说明：多人发起同类通知建议间隔填 0（不同人连续发起都会立即回复）；填 10 代表 10 分钟内同一发信号码只回 1 次。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (onDelete != null && !initialRule?.id.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = onDelete,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("删除这条自动回复规则")
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showCustomExtractor) {
        CustomExtractWizardDialog(
            initialSampleSms = sampleSms,
            onDismiss = { showCustomExtractor = false },
            onInsertTag = { tag, updatedSample ->
                sampleSms = updatedSample
                replyField = insertTokenAtCursor(replyField, tag)
                errorMsg = null
                showCustomExtractor = false
            }
        )
    }
}

private enum class WizardMode(val title: String) {
    POSITIONAL("按前后字词抓取"),
    NTH_NUMBER("抓第几个数字"),
    FIXED_LENGTH("抓固定位数")
}

@Composable
private fun CustomExtractWizardDialog(
    initialSampleSms: String,
    onDismiss: () -> Unit,
    onInsertTag: (tag: String, updatedSample: String) -> Unit
) {
    var mode by remember { mutableStateOf(WizardMode.POSITIONAL) }

    var prefix by remember { mutableStateOf("") }
    var suffix by remember { mutableStateOf("") }
    var targetType by remember { mutableStateOf(ExtractTargetType.NUMBER) }

    var nthChoice by remember { mutableStateOf(1) }

    var fixedLenText by remember { mutableStateOf("6") }
    var fixedKind by remember { mutableStateOf("数字") }

    var fallback by remember { mutableStateOf("") }
    var testSms by remember { mutableStateOf(initialSampleSms) }

    val generatedTag = remember(mode, prefix, suffix, targetType, nthChoice, fixedLenText, fixedKind, fallback) {
        when (mode) {
            WizardMode.POSITIONAL -> RuleEngine.buildPositionalExtractTag(
                prefix = prefix,
                suffix = suffix,
                targetType = targetType,
                fallback = fallback
            )
            WizardMode.NTH_NUMBER -> RuleEngine.buildNthNumberExtractTag(
                index = if (nthChoice > 0) nthChoice else 1,
                isLast = nthChoice == -1,
                fallback = fallback
            )
            WizardMode.FIXED_LENGTH -> RuleEngine.buildFixedLengthExtractTag(
                length = fixedLenText.toIntOrNull()?.coerceIn(1, 32) ?: 6,
                kindLabel = fixedKind,
                fallback = fallback
            )
        }
    }

    val extractedPreview = remember(generatedTag, testSms) {
        RuleEngine.previewReply(template = generatedTag, sampleBody = testSms)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("精准提取短信里的数值或文字") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "选择一种最顺手的方式告诉助手要抓哪段内容：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    WizardMode.entries.forEach { m ->
                        FilterChip(
                            selected = mode == m,
                            onClick = { mode = m },
                            label = { Text(m.title) }
                        )
                    }
                }

                when (mode) {
                    WizardMode.POSITIONAL -> {
                        OutlinedTextField(
                            value = prefix,
                            onValueChange = { prefix = it },
                            label = { Text("在哪个词或符号后面？（可留空）") },
                            placeholder = { Text("例如：工号、单号、房间、（") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("工号", "编号", "房间", "（", "【", "：").forEach { quick ->
                                SuggestionChip(
                                    onClick = { prefix = quick },
                                    label = { Text("填“$quick”") }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = suffix,
                            onValueChange = { suffix = it },
                            label = { Text("到哪个词或符号前面结束？（可留空）") },
                            placeholder = { Text("留空则自动读到标点或结尾；也可填 ）、元") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("）", "】", "元", "，").forEach { quick ->
                                SuggestionChip(
                                    onClick = { suffix = quick },
                                    label = { Text("填“$quick”") }
                                )
                            }
                        }

                        Text("要抓取什么类型的内容？", style = MaterialTheme.typography.labelMedium)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ExtractTargetType.entries.forEach { t ->
                                FilterChip(
                                    selected = targetType == t,
                                    onClick = { targetType = t },
                                    label = { Text(t.label) }
                                )
                            }
                        }
                    }

                    WizardMode.NTH_NUMBER -> {
                        val options = listOf(
                            1 to "第 1 个数值",
                            2 to "第 2 个数值",
                            3 to "第 3 个数值",
                            4 to "第 4 个数值",
                            -1 to "最后一个数值"
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            options.forEach { (idx, label) ->
                                FilterChip(
                                    selected = nthChoice == idx,
                                    onClick = { nthChoice = idx },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }

                    WizardMode.FIXED_LENGTH -> {
                        OutlinedTextField(
                            value = fixedLenText,
                            onValueChange = { fixedLenText = it.filter(Char::isDigit).take(2) },
                            label = { Text("连续多少位？") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("4", "6", "8").forEach { presetLen ->
                                SuggestionChip(
                                    onClick = { fixedLenText = presetLen },
                                    label = { Text("${presetLen}位") }
                                )
                            }
                        }
                        Text("字符种类：", style = MaterialTheme.typography.labelMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("数字" to "纯数字", "字母数字" to "字母+数字", "纯字母" to "纯英文字母")
                                .forEach { (kindKey, kindTitle) ->
                                    FilterChip(
                                        selected = fixedKind == kindKey,
                                        onClick = { fixedKind = kindKey },
                                        label = { Text(kindTitle) }
                                    )
                                }
                        }
                    }
                }

                OutlinedTextField(
                    value = fallback,
                    onValueChange = { fallback = it },
                    label = { Text("如果短信里没找到，用什么词代替？（可留空）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = testSms,
                            onValueChange = { testSms = it },
                            label = { Text("用这句示例短信当场试一下") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = if (extractedPreview.isBlank()) {
                                "当前抓取结果：（未在此示例短信中找到匹配项）"
                            } else {
                                "当前抓取结果：$extractedPreview"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onInsertTag(generatedTag, testSms) }) {
                Text("插入到回复内容")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun TestMatchDialog(onDismiss: () -> Unit) {
    var sender by remember { mutableStateOf("10086") }
    var body by remember {
        mutableStateOf("【工单审批】申请人：李四 发起了用车申请，随机码 194726，请于10分钟内回复 同意194726 完成审批。")
    }
    val decision = remember(sender, body) {
        if (body.isBlank()) null
        else RuleEngine.evaluate(sender = sender, body = body, dryRun = true)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("模拟收短信试一试") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "提示：您可以把下面短信里的名字换成认可名单里或名单外的人名、换一组数字，测试是否只对认可名单回复。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = sender,
                    onValueChange = { sender = it },
                    label = { Text("假如对方号码是") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text("假如收到这条短信") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                if (decision != null) {
                    Surface(
                        color = if (decision.shouldReply) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = decision.reason,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (decision.shouldReply && !decision.replyText.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "实际会回复：${decision.replyText}",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}

@Composable
private fun KeepAliveCheckDialog(
    permissionTick: Int,
    onRequestPermissions: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var checkTick by remember { mutableStateOf(0) }

    val status = remember(permissionTick, checkTick) {
        val receiveGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
        val readGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
        val sendGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED
        val phoneGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        val pm = context.getSystemService(PowerManager::class.java)
        val ignoringBattery = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        val enabledListeners = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ).orEmpty()
        val notifListenerEnabled = enabledListeners.contains(context.packageName)
        Triple(
            receiveGranted && readGranted && sendGranted && phoneGranted,
            ignoringBattery,
            notifListenerEnabled
        )
    }

    val (smsReady, batteryFree, notifReady) = status
    val serviceRunning = remember(checkTick) { AutoReplyForegroundService.isRunning }
    val pendingCount = remember(checkTick) { ReplyPersistenceStore.getPendingCount(context) }
    val lastCatchUpAt = remember(checkTick) { ReplyPersistenceStore.getLastCatchUpAt(context) }
    val lastWatchdogAt = remember(checkTick) { ReplyPersistenceStore.getLastWatchdogAt(context) }
    val expiredSkipCount = remember(checkTick) { ReplyPersistenceStore.getExpiredSkipCount(context) }
    val lastExpiredSkipAt = remember(checkTick) { ReplyPersistenceStore.getLastExpiredSkipAt(context) }
    val oemBrand = remember { OemSettingsNavigator.detectBrand() }
    val oemShortcuts = remember { OemSettingsNavigator.shortcutsForCurrentDevice() }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("保活与自愈体检") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                StatusCheckRow(
                    title = "守护服务与补漏看门狗",
                    passed = serviceRunning,
                    desc = buildString {
                        append(if (serviceRunning) "前台守护运行中" else "前台守护未运行（看门狗每15分钟巡检拉起）")
                        append(" · 待发队列 $pendingCount 条")
                        if (lastCatchUpAt > 0L) {
                            append("\n上次补漏：${timeFmt.format(Date(lastCatchUpAt))}")
                        }
                        if (lastWatchdogAt > 0L) {
                            append(" · 看门狗：${timeFmt.format(Date(lastWatchdogAt))}")
                        }
                    },
                    actionLabel = "立即补漏",
                    onAction = {
                        KeepAliveWatchdogWorker.ensurePeriodic(context)
                        AutoReplyForegroundService.startKeepAlive(context, source = "体检页手动")
                        AutoReplyDispatcher.drainDuePendingReplies(context, trigger = "体检页手动")
                        val scanned = AutoReplyDispatcher.runCatchUpScan(context, trigger = "体检页手动")
                        Toast.makeText(
                            context,
                            "已触发补漏与队列检查（扫描最近10分钟 $scanned 条收件箱短信）",
                            Toast.LENGTH_SHORT
                        ).show()
                        checkTick++
                    }
                )

                StatusCheckRow(
                    title = "已过期不再回复统计（保活晴雨表）",
                    passed = expiredSkipCount == 0,
                    desc = buildString {
                        append("近 7 天超 10 分钟跳过：$expiredSkipCount 次")
                        if (lastExpiredSkipAt > 0L) {
                            append("（最近：${timeFmt.format(Date(lastExpiredSkipAt))}）")
                        }
                        append("\n")
                        when {
                            expiredSkipCount == 0 -> append("保活正常，近 7 天未发生超时漏回（超 7 天自动清零）")
                            expiredSkipCount <= 2 -> append("偶发被杀后台导致超时，建议持续观察（超 7 天自动清零）")
                            else -> append("频繁出现说明保活设置未开全或系统杀后台过凶，请核对下方自启动与电池无限制")
                        }
                    },
                    actionLabel = if (expiredSkipCount > 0) "清零" else null,
                    onAction = {
                        ReplyPersistenceStore.resetExpiredSkipStats(context)
                        Toast.makeText(context, "已清零近 7 天过期跳过计数，可重新观察保活表现", Toast.LENGTH_SHORT).show()
                        checkTick++
                    }
                )

                StatusCheckRow(
                    title = "基础短信与双卡权限",
                    passed = smsReady,
                    desc = if (smsReady) "已授予接收、读取、发送及卡槽识别权限"
                    else "有权限未授予，可能导致收不到或无法识别双卡",
                    actionLabel = if (smsReady) null else "去授权",
                    onAction = {
                        onRequestPermissions()
                        checkTick++
                    }
                )

                StatusCheckRow(
                    title = "电池优化白名单（防杀后台）",
                    passed = batteryFree,
                    desc = if (batteryFree) "已设为无限制，后台更稳"
                    else "建议改为“无限制”，避免锁屏后被系统冻结",
                    actionLabel = if (batteryFree) null else "去设置",
                    onAction = {
                        val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:${context.packageName}")
                        }
                        runCatching { context.startActivity(directIntent) }
                            .onFailure {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                }
                            }
                        checkTick++
                    }
                )

                StatusCheckRow(
                    title = "通知监听兜底与保活",
                    passed = notifReady,
                    desc = if (notifReady) "已开启（国产 ROM 合法高权重保活 + 广播被吞兜底）"
                    else "强烈建议开启！可在短信广播被拦截时兜底捕获",
                    actionLabel = if (notifReady) "查看" else "去开启",
                    onAction = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }
                        checkTick++
                    }
                )

                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "国产手机关键开关直达（当前识别：${oemBrand.displayName}）：",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (oemShortcuts.isNotEmpty()) {
                            oemShortcuts.forEach { shortcut ->
                                OutlinedButton(
                                    onClick = {
                                        OemSettingsNavigator.openShortcut(context, shortcut)
                                        checkTick++
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            text = "${shortcut.title} →",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = shortcut.subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            text = "核对清单：1.「发送短信 / 通知类短信」均设为始终允许；2. 系统「付费短信/特殊权限」设为始终允许；3. 开启自启动并在最近任务加锁。",
                            style = MaterialTheme.typography.bodySmall
                        )
                        TextButton(
                            onClick = {
                                OemSettingsNavigator.openAppDetails(context)
                                checkTick++
                            },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            Text("打开本应用系统设置详情页 →")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                KeepAliveWatchdogWorker.ensurePeriodic(context)
                AutoReplyForegroundService.startKeepAlive(context, source = "体检页刷新")
                checkTick++
            }) {
                Text("刷新状态")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}

@Composable
private fun StatusCheckRow(
    title: String,
    passed: Boolean,
    desc: String,
    actionLabel: String?,
    onAction: () -> Unit
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${if (passed) "✓" else "⚠"} $title",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (actionLabel != null) {
                TextButton(onClick = onAction) {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
private fun ExecutionLogDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var refreshTick by remember { mutableStateOf(0) }
    val logs = remember(refreshTick) { ExecutionLogStore.getLogs(context) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("真实运行与发送回执日志") },
        text = {
            if (logs.isEmpty()) {
                Text(
                    text = "暂无记录。收到真实短信或触发发送后，这里会显示来源通道（广播/收件箱/通知）、卡槽、命中原因以及运营商/系统发送回执。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(logs) { item ->
                        Surface(
                            color = if (item.success) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                            },
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "[${item.channel}] ${item.sender}${if (item.subId > 0) " (卡ID:${item.subId})" else ""}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = formatRecentTime(item.timestampMs),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = item.summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium
                                )
                                if (item.detail.isNotBlank()) {
                                    Text(
                                        text = item.detail,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { refreshTick++ }) {
                    Text("刷新")
                }
                TextButton(onClick = onDismiss) {
                    Text("关闭")
                }
            }
        },
        dismissButton = {
            if (logs.isNotEmpty()) {
                TextButton(
                    onClick = {
                        ExecutionLogStore.clear(context)
                        refreshTick++
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("清空")
                }
            }
        }
    )
}

@Composable
private fun UpdateCheckDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentVersion = remember { AppUpdater.getCurrentVersionName(context) }

    var checking by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf(0) }
    var releaseInfo by remember { mutableStateOf<ReleaseInfo?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure {
                Toast.makeText(context, "无法打开浏览器：$url", Toast.LENGTH_SHORT).show()
            }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("手动检查版本更新") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "当前版本：v$currentVersion\n更新源：GitHub Releases（${AppUpdater.GITHUB_OWNER}/${AppUpdater.GITHUB_REPO}）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "本应用不会在后台静默自动更新，只有您手动点击下方按钮时才会检查和下载新版本。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (checking) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("正在连接 GitHub 查询最新版本...", style = MaterialTheme.typography.bodySmall)
                    }
                }

                if (errorMessage != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = errorMessage!!,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                if (statusMessage != null) {
                    Text(
                        text = statusMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                val info = releaseInfo
                if (info != null) {
                    Surface(
                        color = if (info.isNewer) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = if (info.isNewer) "发现新版本：${info.tagName}" else "当前已是最新版本（${info.tagName}）",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            if (info.notes.isNotBlank()) {
                                Text(
                                    text = info.notes,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            if (info.apkSizeBytes > 0L) {
                                val mb = info.apkSizeBytes / (1024.0 * 1024.0)
                                Text(
                                    text = "安装包大小：${String.format(Locale.US, "%.1f", mb)} MB",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                }

                if (downloading) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(
                            progress = { downloadProgress / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "正在下载安装包：$downloadProgress%",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }

                if (!checking && !downloading) {
                    val infoNow = releaseInfo
                    if (infoNow != null && infoNow.isNewer && !infoNow.apkDownloadUrl.isNullOrBlank()) {
                        Button(
                            onClick = {
                                downloading = true
                                downloadProgress = 0
                                errorMessage = null
                                statusMessage = null
                                scope.launch {
                                    val dlRes = AppUpdater.downloadApk(
                                        context = context,
                                        downloadUrl = infoNow.apkDownloadUrl,
                                        fileName = infoNow.apkFileName ?: "xiyu-${infoNow.tagName}.apk",
                                        onProgress = { pct -> downloadProgress = pct }
                                    )
                                    downloading = false
                                    dlRes.onSuccess { file ->
                                        statusMessage = "下载完成，正在调起系统安装器..."
                                        AppUpdater.installApk(context, file).onFailure { err ->
                                            errorMessage = "调起安装失败（请允许安装未知应用）：${err.message}"
                                        }
                                    }.onFailure { err ->
                                        errorMessage = "下载失败：${err.message ?: "请检查网络或点浏览器下载"}"
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("下载并安装新版 ${infoNow.tagName}")
                        }
                    } else {
                        Button(
                            onClick = {
                                checking = true
                                errorMessage = null
                                statusMessage = null
                                scope.launch {
                                    val res = AppUpdater.checkLatestRelease(context)
                                    checking = false
                                    res.onSuccess { releaseInfo = it }
                                        .onFailure { errorMessage = it.message ?: "检查更新失败" }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (releaseInfo == null) "立即检查新版本" else "重新检查")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                openUrl(releaseInfo?.htmlUrl ?: AppUpdater.RELEASES_PAGE_URL)
            }) {
                Text("浏览器打开 GitHub")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}
