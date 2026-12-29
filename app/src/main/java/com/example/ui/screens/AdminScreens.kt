package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ExitToApp
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MonetizationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.entity.GameEntity
import com.example.data.local.entity.UserEntity
import com.example.ui.theme.BorderStroke
import com.example.ui.theme.CrimsonRed
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.DarkSurfaceCard
import com.example.ui.theme.DarkSurfaceVariant
import com.example.ui.theme.EmeraldGreen
import com.example.ui.theme.GoldDark
import com.example.ui.theme.GoldLight
import com.example.ui.theme.GoldPrimary
import com.example.ui.theme.SaffronAccent
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.viewmodel.MahakalViewModel
import java.text.NumberFormat
import java.util.Locale

@Composable
fun AdminDashboardScreen(
    admin: UserEntity,
    viewModel: MahakalViewModel
) {
    val agents by viewModel.allAgents.collectAsState()
    val users by viewModel.allUsers.collectAsState()
    val games by viewModel.allGames.collectAsState()
    val transactions by viewModel.allTransactions.collectAsState()
    val auditLogs by viewModel.allAuditLogs.collectAsState()
    val reconciliationReport by viewModel.reconciliationReport.collectAsState()
    val analyticsReport by viewModel.analyticsReport.collectAsState()
    val securityDashboard by viewModel.securityDashboard.collectAsState()
    val notifications by viewModel.userNotifications.collectAsState()
    val selectedGameEntries by viewModel.selectedGameEntries.collectAsState()
    val unreadCount = notifications.count { !it.isRead }
    val allRecipients = remember(agents, users) { agents + users }

    var selectedTab by remember { mutableIntStateOf(0) }
    val tabTitles = listOf(
        "1. Dashboard",
        "2. Agents",
        "3. Users",
        "4. Coin Mgmt",
        "5. Transactions",
        "6. Games",
        "7. Analytics",
        "8. Audit Logs",
        "9. Settings",
        "10. Profile"
    )

    var showCreateAgentDialog by remember { mutableStateOf(false) }
    var showTransferDialog by remember { mutableStateOf<UserEntity?>(null) }
    var showDeductDialog by remember { mutableStateOf<UserEntity?>(null) }
    var showPickTransferRecipient by remember { mutableStateOf(false) }
    var showPickDeductRecipient by remember { mutableStateOf(false) }
    var showUserDetailsDialog by remember { mutableStateOf<UserEntity?>(null) }
    var showChangePasswordDialog by remember { mutableStateOf(false) }
    var showCreateGameDialog by remember { mutableStateOf(false) }
    var showEditGameDialog by remember { mutableStateOf<GameEntity?>(null) }
    var showConfigApiDialog by remember { mutableStateOf<GameEntity?>(null) }
    var showDeclareResultDialog by remember { mutableStateOf<GameEntity?>(null) }
    var showGameEntriesDialog by remember { mutableStateOf<GameEntity?>(null) }
    var showNotificationsDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DarkSurface)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(GoldPrimary.copy(alpha = 0.2f))
                            .border(1.5.dp, GoldPrimary, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = GoldPrimary, modifier = Modifier.size(20.dp))
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "MAHAKAL ADMIN DASHBOARD",
                            fontWeight = FontWeight.Black,
                            color = GoldPrimary,
                            fontSize = 15.sp,
                            letterSpacing = 0.5.sp
                        )
                        Text(
                            text = "ROOT CONTROL CENTER • @${admin.username}",
                            color = TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.BadgedBox(
                        badge = {
                            if (unreadCount > 0) {
                                androidx.compose.material3.Badge(containerColor = CrimsonRed, contentColor = Color.White) {
                                    Text("$unreadCount")
                                }
                            }
                        }
                    ) {
                        IconButton(
                            onClick = { showNotificationsDialog = true },
                            modifier = Modifier.testTag("admin_notifications_button")
                        ) {
                            Icon(Icons.Default.Notifications, contentDescription = "Notifications", tint = GoldPrimary)
                        }
                    }
                    IconButton(
                        onClick = { viewModel.syncFromBackend("ADMIN") },
                        modifier = Modifier.testTag("admin_sync_button")
                    ) {
                        Icon(Icons.Default.CloudSync, contentDescription = "Sync", tint = GoldPrimary)
                    }
                    IconButton(
                        onClick = { viewModel.logout() },
                        modifier = Modifier.testTag("admin_header_logout_button")
                    ) {
                        Icon(Icons.Default.ExitToApp, contentDescription = "Logout", tint = CrimsonRed)
                    }
                }
            }
        },
        containerColor = DarkBackground
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            BalanceCard(
                user = admin,
                onTransferCoins = {
                    if (allRecipients.isNotEmpty()) {
                        showPickTransferRecipient = true
                    }
                }
            )

            // Scrollable Tab Navigation across all 10 Admin modules
            ScrollableTabRow(
                selectedTabIndex = selectedTab,
                containerColor = DarkBackground,
                contentColor = GoldPrimary,
                edgePadding = 12.dp,
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                        color = GoldPrimary,
                        height = 3.dp
                    )
                }
            ) {
                tabTitles.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = {
                            Text(
                                text = title,
                                fontWeight = if (selectedTab == index) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 12.sp,
                                color = if (selectedTab == index) GoldPrimary else TextSecondary
                            )
                        }
                    )
                }
            }

            when (selectedTab) {
                0 -> AdminOverviewTab(
                    admin = admin,
                    agentCount = agents.size,
                    userCount = users.size,
                    totalCirculating = admin.balance + agents.sumOf { it.balance } + users.sumOf { it.balance },
                    onNavigate = { selectedTab = it }
                )
                1 -> AdminAgentsList(
                    agents = agents,
                    onAddAgent = { showCreateAgentDialog = true },
                    onTransferCoins = { showTransferDialog = it },
                    onDeductCoins = { showDeductDialog = it },
                    onToggleStatus = { agent -> viewModel.toggleAgentStatus(agent) },
                    onViewDetails = { showUserDetailsDialog = it }
                )
                2 -> AdminUsersList(
                    users = users,
                    onTransferCoins = { showTransferDialog = it },
                    onDeductCoins = { showDeductDialog = it },
                    onToggleStatus = { user ->
                        val newSt = if (user.status == "ACTIVE") "DISABLED" else "ACTIVE"
                        viewModel.toggleUserStatus(user.id, newSt)
                    },
                    onViewDetails = { showUserDetailsDialog = it }
                )
                3 -> AdminCoinsTab(
                    admin = admin,
                    agents = agents,
                    users = users,
                    onTransferCoins = { if (allRecipients.isNotEmpty()) showPickTransferRecipient = true },
                    onDeductCoins = { if (allRecipients.isNotEmpty()) showPickDeductRecipient = true }
                )
                4 -> AdminTransactionsTab(
                    transactions = transactions
                )
                5 -> AdminGamesList(
                    games = games,
                    onCreateGame = { showCreateGameDialog = true },
                    onEditGame = { showEditGameDialog = it },
                    onToggleStatus = { game ->
                        val newSt = if (game.status in setOf("OPEN", "ACTIVE", "SCHEDULED")) "CLOSED" else "OPEN"
                        viewModel.toggleGameStatus(game.id, newSt)
                    },
                    onConfigApi = { showConfigApiDialog = it },
                    onDeclareResult = { showDeclareResultDialog = it },
                    onCancelGame = { game -> viewModel.cancelGame(game.id, "Cancelled by Administrator") },
                    onViewEntries = { game ->
                        viewModel.loadGameEntries(game.id)
                        showGameEntriesDialog = game
                    }
                )
                6 -> AdminGameAnalyticsTab(
                    games = games,
                    transactions = transactions,
                    analyticsReport = analyticsReport
                )
                7 -> AdminAuditLogsTab(
                    logs = auditLogs
                )
                8 -> AdminReportsTab(
                    reconciliationReport = reconciliationReport,
                    securityDashboard = securityDashboard,
                    onRefresh = { viewModel.syncFromBackend("ADMIN") }
                )
                9 -> AdminProfileTab(
                    admin = admin,
                    onLogout = { viewModel.logout() },
                    onChangePassword = { showChangePasswordDialog = true },
                    onSyncServer = { viewModel.syncFromBackend("ADMIN") }
                )
            }
        }
    }

    // Appoint Agent Dialog
    if (showCreateAgentDialog) {
        var agentUsername by remember { mutableStateOf("") }
        var agentFullName by remember { mutableStateOf("") }
        var agentPassword by remember { mutableStateOf("") }
        var initialCoins by remember { mutableStateOf("0") }

        AlertDialog(
            onDismissRequest = { showCreateAgentDialog = false },
            containerColor = DarkSurfaceCard,
            title = { Text("Appoint Regional Agent", color = GoldPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Create a new downline regional agent node.", color = TextSecondary, fontSize = 13.sp)
                    OutlinedTextField(
                        value = agentUsername,
                        onValueChange = { agentUsername = it },
                        label = { Text("Agent Login ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("agent_username_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    OutlinedTextField(
                        value = agentFullName,
                        onValueChange = { agentFullName = it },
                        label = { Text("Full Name / Region") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("agent_fullname_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    OutlinedTextField(
                        value = agentPassword,
                        onValueChange = { agentPassword = it },
                        label = { Text("Initial Password (min 8 chars)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth().testTag("agent_password_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    OutlinedTextField(
                        value = initialCoins,
                        onValueChange = { initialCoins = it },
                        label = { Text("Initial Coin Allocation (Optional)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("agent_coins_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val coins = initialCoins.toLongOrNull() ?: 0L
                        if (agentUsername.isNotBlank() && agentPassword.length >= 8 && coins >= 0L) {
                            viewModel.createAgent(agentUsername, agentFullName.ifBlank { agentUsername }, coins, agentPassword)
                            showCreateAgentDialog = false
                        }
                    },
                    enabled = agentUsername.isNotBlank() && agentPassword.length >= 8,
                    colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = Color.Black),
                    modifier = Modifier.testTag("confirm_create_agent_button")
                ) {
                    Text("APPOINT", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateAgentDialog = false }) {
                    Text("CANCEL", color = TextSecondary)
                }
            }
        )
    }

    // Transfer Dialog
    showTransferDialog?.let { targetAgent ->
        var transferAmount by remember { mutableStateOf("100000") }
        var notes by remember { mutableStateOf("Treasury replenishment") }

        AlertDialog(
            onDismissRequest = { showTransferDialog = null },
            containerColor = DarkSurfaceCard,
            title = { Text("Transfer Coins to Agent", color = GoldPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Recipient: ${targetAgent.fullName} (${targetAgent.username})", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = transferAmount,
                        onValueChange = { transferAmount = it },
                        label = { Text("Amount of Coins") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("transfer_amount_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    OutlinedTextField(
                        value = notes,
                        onValueChange = { notes = it },
                        label = { Text("Ledger Note / Reason") },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val amt = transferAmount.toLongOrNull() ?: 0L
                        if (amt > 0) {
                            viewModel.transferCoins(targetAgent.id, amt, notes)
                            showTransferDialog = null
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = Color.Black)
                ) {
                    Text("TRANSFER", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showTransferDialog = null }) {
                    Text("CANCEL", color = TextSecondary)
                }
            }
        )
    }

    // Deduct Dialog
    showDeductDialog?.let { targetUser ->
        var deductAmount by remember { mutableStateOf("1000") }
        var reason by remember { mutableStateOf("Administrative Deduction") }
        AlertDialog(
            onDismissRequest = { showDeductDialog = null },
            containerColor = DarkSurfaceCard,
            title = { Text("Deduct Virtual Coins", color = CrimsonRed, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Target: ${targetUser.fullName} (@${targetUser.username})", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    Text("Current Balance: ${formatCoins(targetUser.balance)}", color = GoldLight, fontSize = 12.sp)
                    OutlinedTextField(
                        value = deductAmount,
                        onValueChange = { deductAmount = it },
                        label = { Text("Amount of Coins") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("deduct_amount_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CrimsonRed,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it },
                        label = { Text("Reason / Audit Note") },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CrimsonRed,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val amt = deductAmount.toLongOrNull() ?: 0L
                        if (amt > 0) {
                            viewModel.deductCoins(targetUser.id, amt, reason)
                            showDeductDialog = null
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonRed, contentColor = Color.White)
                ) {
                    Text("CONFIRM DEDUCTION", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeductDialog = null }) {
                    Text("CANCEL", color = TextSecondary)
                }
            }
        )
    }

    // User/Agent Details Dialog
    showUserDetailsDialog?.let { targetUser ->
        UserDetailsDialog(
            user = targetUser,
            onDismiss = { showUserDetailsDialog = null },
            onResetPassword = { newPw -> viewModel.resetAccountPassword(targetUser.id, newPw) },
            onToggleStatus = {
                if (targetUser.role == "AGENT") {
                    viewModel.toggleAgentStatus(targetUser)
                } else {
                    val newSt = if (targetUser.status == "ACTIVE") "DISABLED" else "ACTIVE"
                    viewModel.toggleUserStatus(targetUser.id, newSt)
                }
            }
        )
    }

    // Change Password Dialog
    if (showChangePasswordDialog) {
        var currentPass by remember { mutableStateOf("") }
        var newPass by remember { mutableStateOf("") }
        var isCurrentPassVisible by remember { mutableStateOf(false) }
        var isNewPassVisible by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showChangePasswordDialog = false },
            containerColor = DarkSurfaceCard,
            title = { Text("Change Admin Password", color = GoldPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = currentPass,
                        onValueChange = { currentPass = it },
                        label = { Text("Current Password") },
                        visualTransformation = if (isCurrentPassVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { isCurrentPassVisible = !isCurrentPassVisible }) {
                                Icon(if (isCurrentPassVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = null)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    OutlinedTextField(
                        value = newPass,
                        onValueChange = { newPass = it },
                        label = { Text("New Password (min 8 chars)") },
                        visualTransformation = if (isNewPassVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { isNewPassVisible = !isNewPassVisible }) {
                                Icon(if (isNewPassVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = null)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (currentPass.isNotBlank() && newPass.length >= 8) {
                            viewModel.changePassword(currentPass, newPass)
                            showChangePasswordDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = Color.Black)
                ) {
                    Text("UPDATE PASSWORD", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showChangePasswordDialog = false }) {
                    Text("CANCEL", color = TextSecondary)
                }
            }
        )
    }

    // Create Custom Game Dialog
    if (showCreateGameDialog) {
        var title by remember { mutableStateOf("") }
        var category by remember { mutableStateOf("CUSTOM_API") }
        var multiplier by remember { mutableStateOf("9.5") }
        var minCoins by remember { mutableStateOf("100") }
        var maxCoins by remember { mutableStateOf("25000") }
        var apiLink by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showCreateGameDialog = false },
            containerColor = DarkSurfaceCard,
            title = { Text("Add Custom Game", color = GoldPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Game Title (e.g. Kalyan Night)") },
                        modifier = Modifier.fillMaxWidth().testTag("game_title_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    OutlinedTextField(
                        value = category,
                        onValueChange = { category = it },
                        label = { Text("Category / Type") },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    OutlinedTextField(
                        value = multiplier,
                        onValueChange = { multiplier = it },
                        label = { Text("Multiplier (e.g. 9.5x)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = minCoins,
                            onValueChange = { minCoins = it },
                            label = { Text("Min Coins") },
                            modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = GoldPrimary,
                                unfocusedBorderColor = BorderStroke,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            )
                        )
                        OutlinedTextField(
                            value = maxCoins,
                            onValueChange = { maxCoins = it },
                            label = { Text("Max Coins") },
                            modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = GoldPrimary,
                                unfocusedBorderColor = BorderStroke,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            )
                        )
                    }
                    OutlinedTextField(
                        value = apiLink,
                        onValueChange = { apiLink = it },
                        label = { Text("Game API / Stream Link (Optional)") },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val mult = multiplier.toDoubleOrNull() ?: 2.0
                        val min = minCoins.toLongOrNull() ?: 50L
                        val max = maxCoins.toLongOrNull() ?: 10000L
                        if (title.isNotBlank()) {
                            viewModel.createCustomGame(title, category, min, max, mult, apiLink)
                            showCreateGameDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = Color.Black),
                    modifier = Modifier.testTag("confirm_create_game_button")
                ) {
                    Text("PUBLISH GAME", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateGameDialog = false }) {
                    Text("CANCEL", color = TextSecondary)
                }
            }
        )
    }

    // Edit Game Dialog
    showEditGameDialog?.let { game ->
        var editTitle by remember { mutableStateOf(game.title) }
        var editCategory by remember { mutableStateOf(game.category) }
        var editMultiplier by remember { mutableStateOf(game.multiplier.toString()) }
        var editMinCoins by remember { mutableStateOf(game.minCoins.toString()) }
        var editMaxCoins by remember { mutableStateOf(game.maxCoins.toString()) }
        var editApiLink by remember { mutableStateOf(game.apiLink) }

        AlertDialog(
            onDismissRequest = { showEditGameDialog = null },
            containerColor = DarkSurfaceCard,
            title = { Text("Edit Game Details", color = GoldPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editTitle,
                        onValueChange = { editTitle = it },
                        label = { Text("Game Title") },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    OutlinedTextField(
                        value = editMultiplier,
                        onValueChange = { editMultiplier = it },
                        label = { Text("Multiplier") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = editMinCoins,
                            onValueChange = { editMinCoins = it },
                            label = { Text("Min Coins") },
                            modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = GoldPrimary,
                                unfocusedBorderColor = BorderStroke,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            )
                        )
                        OutlinedTextField(
                            value = editMaxCoins,
                            onValueChange = { editMaxCoins = it },
                            label = { Text("Max Coins") },
                            modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = GoldPrimary,
                                unfocusedBorderColor = BorderStroke,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            )
                        )
                    }
                    OutlinedTextField(
                        value = editApiLink,
                        onValueChange = { editApiLink = it },
                        label = { Text("API / Stream Link") },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val mult = editMultiplier.toDoubleOrNull() ?: game.multiplier
                        val min = editMinCoins.toLongOrNull() ?: game.minCoins
                        val max = editMaxCoins.toLongOrNull() ?: game.maxCoins
                        if (editTitle.isNotBlank()) {
                            viewModel.editGame(game.id, editTitle, editCategory, min, max, mult, editApiLink)
                            showEditGameDialog = null
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = Color.Black)
                ) {
                    Text("SAVE CHANGES", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditGameDialog = null }) {
                    Text("CANCEL", color = TextSecondary)
                }
            }
        )
    }

    // Configure API Dialog
    showConfigApiDialog?.let { game ->
        var apiLinkInput by remember { mutableStateOf(game.apiLink) }
        AlertDialog(
            onDismissRequest = { showConfigApiDialog = null },
            containerColor = DarkSurfaceCard,
            title = { Text("Configure Game API / Link", color = GoldPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text("Configure external contest data source or live stream link for ${game.title}:", color = TextSecondary, fontSize = 13.sp)
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = apiLinkInput,
                        onValueChange = { apiLinkInput = it },
                        label = { Text("API Endpoint / Stream URL") },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.configureGameApi(game.id, apiLinkInput.trim())
                        showConfigApiDialog = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = Color.Black)
                ) {
                    Text("SAVE API LINK", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfigApiDialog = null }) {
                    Text("CANCEL", color = TextSecondary)
                }
            }
        )
    }

    // Declare Result Dialog
    showDeclareResultDialog?.let { game ->
        var winningOption by remember(game.id) { mutableStateOf("") }
        val gameOptions = remember(game.id, game.optionsJson, game.category) { parseGameOptions(game) }
        AlertDialog(
            onDismissRequest = { showDeclareResultDialog = null },
            containerColor = DarkSurfaceCard,
            title = { Text("Declare Result & Pay Winners", color = GoldPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Settling: ${game.title}", color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    Text("Multiplier: ${game.multiplier}x", color = GoldLight, fontSize = 12.sp)
                    Text("Tap a contest option or enter code:", color = TextSecondary, fontSize = 11.sp)
                    gameOptions.chunked(4).forEach { rowOpts ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowOpts.forEach { opt ->
                                val selected = winningOption.equals(opt.optionCode, ignoreCase = true)
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(if (selected) EmeraldGreen else DarkSurfaceVariant)
                                        .border(1.dp, if (selected) EmeraldGreen else BorderStroke, RoundedCornerShape(6.dp))
                                        .clickable { winningOption = opt.optionCode }
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = opt.optionCode,
                                        color = if (selected) Color.Black else TextPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = winningOption,
                        onValueChange = { winningOption = it },
                        label = { Text("Winning Option Code") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("winning_option_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = GoldPrimary,
                            unfocusedBorderColor = BorderStroke,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (winningOption.isNotBlank()) {
                            viewModel.finalizeGameResult(game.id, winningOption.trim())
                            showDeclareResultDialog = null
                        }
                    },
                    enabled = winningOption.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldGreen, contentColor = Color.Black),
                    modifier = Modifier.testTag("confirm_declare_button")
                ) {
                    Text("FINALIZE & PAY", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeclareResultDialog = null }) {
                    Text("CANCEL", color = TextSecondary)
                }
            }
        )
    }
    if (showPickTransferRecipient) {
        RecipientPickerDialog(
            title = "Select Account to Credit",
            recipients = allRecipients,
            onDismiss = { showPickTransferRecipient = false },
            onSelect = {
                showPickTransferRecipient = false
                showTransferDialog = it
            }
        )
    }

    if (showPickDeductRecipient) {
        RecipientPickerDialog(
            title = "Select Account to Recall Coins",
            recipients = allRecipients,
            onDismiss = { showPickDeductRecipient = false },
            onSelect = {
                showPickDeductRecipient = false
                showDeductDialog = it
            }
        )
    }

    if (showNotificationsDialog) {
        AlertDialog(
            onDismissRequest = { showNotificationsDialog = false },
            containerColor = DarkSurfaceCard,
            title = { Text("Notifications ($unreadCount unread)", color = GoldPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Box(modifier = Modifier.fillMaxWidth().height(280.dp)) {
                    NotificationsView(
                        notifications = notifications,
                        onMarkRead = { viewModel.markNotificationRead(it) }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showNotificationsDialog = false }) {
                    Text("CLOSE", color = GoldPrimary, fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    showGameEntriesDialog?.let { game ->
        AlertDialog(
            onDismissRequest = { showGameEntriesDialog = null },
            containerColor = DarkSurfaceCard,
            title = { Text("Entries: ${game.title}", color = GoldPrimary, fontWeight = FontWeight.Bold) },
            text = {
                if (selectedGameEntries.isEmpty()) {
                    Text("No player entries recorded for this contest yet.", color = TextSecondary, fontSize = 13.sp)
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().height(300.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(selectedGameEntries) { entry ->
                            val loginId = (entry["user_login_id"] ?: entry["user_full_name"] ?: entry["user_id"] ?: "Player").toString()
                            val optCode = (entry["option_code"] ?: entry["option_id"] ?: "-").toString()
                            val stake = (entry["coin_amount"] as? Number)?.toLong() ?: entry["coin_amount"]?.toString()?.toLongOrNull() ?: 0L
                            val reward = (entry["reward_amount"] as? Number)?.toLong() ?: entry["reward_amount"]?.toString()?.toLongOrNull() ?: 0L
                            val status = (entry["status"] ?: "CONFIRMED").toString()
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = DarkSurfaceVariant),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("@$loginId • Pick [$optCode]", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                        Text("Stake: ${formatCoins(stake)} • Status: $status", color = TextSecondary, fontSize = 11.sp)
                                    }
                                    if (reward > 0L) {
                                        Text("+${formatCoins(reward)}", color = EmeraldGreen, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showGameEntriesDialog = null }) {
                    Text("CLOSE", color = GoldPrimary, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
fun AdminDashboardView(
    admin: UserEntity,
    viewModel: MahakalViewModel,
    agents: List<UserEntity> = emptyList(),
    users: List<UserEntity> = emptyList(),
    games: List<GameEntity> = emptyList()
) {
    AdminDashboardScreen(admin = admin, viewModel = viewModel)
}

@Composable
fun RecipientPickerDialog(
    title: String,
    recipients: List<UserEntity>,
    onDismiss: () -> Unit,
    onSelect: (UserEntity) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(recipients, query) {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) recipients
        else recipients.filter {
            it.fullName.lowercase(Locale.US).contains(q) ||
                it.username.lowercase(Locale.US).contains(q) ||
                it.role.lowercase(Locale.US).contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DarkSurfaceCard,
        title = { Text(title, color = GoldPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search name, @id, or role") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextSecondary) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("recipient_picker_search"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = GoldPrimary,
                        unfocusedBorderColor = BorderStroke,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    )
                )
                if (filtered.isEmpty()) {
                    Text("No matching accounts found.", color = TextSecondary, fontSize = 13.sp)
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().height(260.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filtered, key = { it.id }) { acct ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelect(acct) },
                                colors = CardDefaults.cardColors(containerColor = DarkBackground),
                                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${acct.fullName} (${acct.role})", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        Text("@${acct.username} • ${acct.status}", color = TextSecondary, fontSize = 11.sp)
                                    }
                                    Text(formatCoins(acct.balance), color = GoldPrimary, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL", color = TextSecondary)
            }
        }
    )
}

@Composable
fun AdminAgentsList(
    agents: List<UserEntity>,
    onAddAgent: () -> Unit,
    onTransferCoins: (UserEntity) -> Unit,
    onDeductCoins: (UserEntity) -> Unit,
    onToggleStatus: (UserEntity) -> Unit,
    onViewDetails: (UserEntity) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    val filteredAgents = remember(agents, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.US)
        if (q.isEmpty()) agents
        else agents.filter {
            it.fullName.lowercase(Locale.US).contains(q) ||
                it.username.lowercase(Locale.US).contains(q) ||
                it.status.lowercase(Locale.US).contains(q)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "APPOINTED AGENTS (${filteredAgents.size}/${agents.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = GoldLight,
                    fontWeight = FontWeight.Bold
                )
                Button(
                    onClick = onAddAgent,
                    colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = Color.Black),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.testTag("add_agent_fab")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("NEW AGENT", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Search agents by name, @id, or status") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextSecondary) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("admin_agents_search"),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = GoldPrimary,
                    unfocusedBorderColor = BorderStroke,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                )
            )
        }

        items(filteredAgents) { agent ->
            Card(
                modifier = Modifier.fillMaxWidth().clickable { onViewDetails(agent) },
                colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = agent.fullName,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 16.sp
                            )
                            Text(
                                text = "@${agent.username}",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (agent.status == "ACTIVE") EmeraldGreen.copy(alpha = 0.2f) else CrimsonRed.copy(alpha = 0.2f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = agent.status,
                                color = if (agent.status == "ACTIVE") EmeraldGreen else CrimsonRed,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("HOLDING BALANCE", fontSize = 10.sp, color = TextMuted)
                            Text(
                                text = NumberFormat.getNumberInstance(Locale.US).format(agent.balance) + " COINS",
                                color = GoldPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = { onViewDetails(agent) },
                                colors = ButtonDefaults.buttonColors(containerColor = DarkBackground, contentColor = TextSecondary),
                                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text("INFO", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }

                            Button(
                                onClick = { onTransferCoins(agent) },
                                colors = ButtonDefaults.buttonColors(containerColor = DarkBackground, contentColor = GoldPrimary),
                                border = androidx.compose.foundation.BorderStroke(1.dp, GoldPrimary),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text("CREDIT", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }

                            Button(
                                onClick = { onDeductCoins(agent) },
                                colors = ButtonDefaults.buttonColors(containerColor = DarkBackground, contentColor = CrimsonRed),
                                border = androidx.compose.foundation.BorderStroke(1.dp, CrimsonRed),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text("DEDUCT", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }

                            Button(
                                onClick = { onToggleStatus(agent) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (agent.status == "ACTIVE") CrimsonRed.copy(alpha = 0.2f) else EmeraldGreen.copy(alpha = 0.2f),
                                    contentColor = if (agent.status == "ACTIVE") CrimsonRed else EmeraldGreen
                                ),
                                border = androidx.compose.foundation.BorderStroke(1.dp, if (agent.status == "ACTIVE") CrimsonRed else EmeraldGreen),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(if (agent.status == "ACTIVE") "DISABLE" else "ENABLE", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AdminGamesList(
    games: List<GameEntity>,
    onCreateGame: () -> Unit,
    onEditGame: (GameEntity) -> Unit,
    onToggleStatus: (GameEntity) -> Unit,
    onConfigApi: (GameEntity) -> Unit,
    onDeclareResult: (GameEntity) -> Unit,
    onCancelGame: (GameEntity) -> Unit = {},
    onViewEntries: (GameEntity) -> Unit = {}
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "PLATFORM GAMES (${games.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = GoldLight,
                    fontWeight = FontWeight.Bold
                )
                Button(
                    onClick = onCreateGame,
                    colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = Color.Black),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.testTag("create_game_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("NEW GAME", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        items(games) { game ->
            val isPlayable = game.status in setOf("OPEN", "ACTIVE", "SCHEDULED")
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = game.title,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            fontSize = 16.sp
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (isPlayable) EmeraldGreen.copy(alpha = 0.2f) else CrimsonRed.copy(alpha = 0.2f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = game.status,
                                color = if (isPlayable) EmeraldGreen else CrimsonRed,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("MULTIPLIER: ${game.multiplier}x", color = GoldPrimary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text("LIMIT: ${game.minCoins} - ${game.maxCoins} COINS", color = TextSecondary, fontSize = 12.sp)
                    }

                    if (game.apiLink.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "API / LINK: ${game.apiLink}",
                            color = SaffronAccent,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }

                    if (game.winningOption != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "SETTLED WINNER: [${game.winningOption}]",
                            color = EmeraldGreen,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onEditGame(game) },
                            colors = ButtonDefaults.buttonColors(containerColor = DarkBackground, contentColor = GoldPrimary),
                            border = androidx.compose.foundation.BorderStroke(1.dp, GoldPrimary),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("EDIT", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }

                        Button(
                            onClick = { onToggleStatus(game) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isPlayable) CrimsonRed.copy(alpha = 0.2f) else EmeraldGreen.copy(alpha = 0.2f),
                                contentColor = if (isPlayable) CrimsonRed else EmeraldGreen
                            ),
                            border = androidx.compose.foundation.BorderStroke(1.dp, if (isPlayable) CrimsonRed else EmeraldGreen),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isPlayable) "DISABLE" else "ENABLE", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }

                        Button(
                            onClick = { onConfigApi(game) },
                            colors = ButtonDefaults.buttonColors(containerColor = DarkBackground, contentColor = TextSecondary),
                            border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("API", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Button(
                        onClick = { onViewEntries(game) },
                        colors = ButtonDefaults.buttonColors(containerColor = DarkBackground, contentColor = GoldLight),
                        border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.ReceiptLong, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("ENTRIES", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }

                    if (game.status !in setOf("COMPLETED", "SETTLED", "CANCELLED")) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { onDeclareResult(game) },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = SaffronAccent, contentColor = Color.White),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("DECLARE RESULT", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            }
                            Button(
                                onClick = { onCancelGame(game) },
                                colors = ButtonDefaults.buttonColors(containerColor = CrimsonRed.copy(alpha = 0.18f), contentColor = CrimsonRed),
                                border = androidx.compose.foundation.BorderStroke(1.dp, CrimsonRed),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("CANCEL & REFUND", fontWeight = FontWeight.Bold, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AdminOverviewTab(
    admin: UserEntity,
    agentCount: Int,
    userCount: Int,
    totalCirculating: Long,
    onNavigate: (Int) -> Unit = {}
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "SYSTEM METRICS & PLATFORM HEALTH",
                style = MaterialTheme.typography.titleMedium,
                color = GoldLight,
                fontWeight = FontWeight.Bold
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricCard(
                    title = "CIRCULATING COINS",
                    value = NumberFormat.getNumberInstance(Locale.US).format(totalCirculating),
                    modifier = Modifier.weight(1f)
                )
                MetricCard(
                    title = "TREASURY RESERVE",
                    value = NumberFormat.getNumberInstance(Locale.US).format(admin.balance),
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricCard(
                    title = "ACTIVE AGENTS",
                    value = "$agentCount",
                    modifier = Modifier.weight(1f)
                )
                MetricCard(
                    title = "REGISTERED USERS",
                    value = "$userCount",
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            Text(
                text = "ADMINISTRATIVE CONTROL MODULES",
                style = MaterialTheme.typography.titleSmall,
                color = GoldPrimary,
                fontWeight = FontWeight.Bold
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onNavigate(1) },
                    colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceCard, contentColor = GoldPrimary),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).testTag("quick_nav_agents")
                ) {
                    Text("AGENTS ($agentCount)", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Button(
                    onClick = { onNavigate(2) },
                    colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceCard, contentColor = GoldPrimary),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).testTag("quick_nav_users")
                ) {
                    Text("USERS ($userCount)", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onNavigate(3) },
                    colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceCard, contentColor = GoldLight),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).testTag("quick_nav_coins")
                ) {
                    Text("COIN MGMT", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Button(
                    onClick = { onNavigate(4) },
                    colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceCard, contentColor = GoldLight),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).testTag("quick_nav_txs")
                ) {
                    Text("TRANSACTIONS", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onNavigate(5) },
                    colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceCard, contentColor = TextPrimary),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).testTag("quick_nav_games")
                ) {
                    Text("GAMES", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Button(
                    onClick = { onNavigate(6) },
                    colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceCard, contentColor = TextPrimary),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).testTag("quick_nav_analytics")
                ) {
                    Text("ANALYTICS", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onNavigate(7) },
                    colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceCard, contentColor = TextSecondary),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).testTag("quick_nav_audit")
                ) {
                    Text("AUDIT LOGS", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Button(
                    onClick = { onNavigate(8) },
                    colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceCard, contentColor = TextSecondary),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f).testTag("quick_nav_settings")
                ) {
                    Text("SETTINGS", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("CRYPTOGRAPHIC INTEGRITY GUARANTEE", fontWeight = FontWeight.Bold, color = GoldPrimary, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Every transaction is recorded with double-entry ledger bookkeeping. Balances cannot be modified without audit trail logging and matching debit-credit counterparty balances.",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
            }
        }
    }
}

@Composable
fun MetricCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
        shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(text = title, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = TextMuted)
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = value, fontSize = 18.sp, fontWeight = FontWeight.Black, color = Color.White)
        }
    }
}

@Composable
fun AdminUsersList(
    users: List<UserEntity>,
    onTransferCoins: (UserEntity) -> Unit,
    onDeductCoins: (UserEntity) -> Unit,
    onToggleStatus: (UserEntity) -> Unit,
    onViewDetails: (UserEntity) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    val filteredUsers = remember(users, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.US)
        if (q.isEmpty()) users
        else users.filter {
            it.fullName.lowercase(Locale.US).contains(q) ||
                it.username.lowercase(Locale.US).contains(q) ||
                it.status.lowercase(Locale.US).contains(q) ||
                (it.agentId?.lowercase(Locale.US)?.contains(q) == true)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "REGISTERED USERS DIRECTORY (${filteredUsers.size}/${users.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = GoldLight,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Search users by name, @id, agent, or status") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextSecondary) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("admin_users_search"),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = GoldPrimary,
                    unfocusedBorderColor = BorderStroke,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                )
            )
        }

        items(filteredUsers) { player ->
            Card(
                modifier = Modifier.fillMaxWidth().clickable { onViewDetails(player) },
                colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = player.fullName,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 16.sp
                            )
                            Text(
                                text = "@${player.username} • Agent: ${player.agentId ?: "DIRECT/ROOT"}",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (player.status == "ACTIVE") EmeraldGreen.copy(alpha = 0.2f) else CrimsonRed.copy(alpha = 0.2f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = player.status,
                                color = if (player.status == "ACTIVE") EmeraldGreen else CrimsonRed,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("COIN BALANCE", fontSize = 10.sp, color = TextMuted)
                            Text(
                                text = NumberFormat.getNumberInstance(Locale.US).format(player.balance) + " COINS",
                                color = GoldPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = { onViewDetails(player) },
                                colors = ButtonDefaults.buttonColors(containerColor = DarkBackground, contentColor = TextSecondary),
                                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text("INFO", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }

                            Button(
                                onClick = { onTransferCoins(player) },
                                colors = ButtonDefaults.buttonColors(containerColor = DarkBackground, contentColor = GoldPrimary),
                                border = androidx.compose.foundation.BorderStroke(1.dp, GoldPrimary),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text("CREDIT", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }

                            Button(
                                onClick = { onDeductCoins(player) },
                                colors = ButtonDefaults.buttonColors(containerColor = DarkBackground, contentColor = CrimsonRed),
                                border = androidx.compose.foundation.BorderStroke(1.dp, CrimsonRed),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text("DEDUCT", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }

                            Button(
                                onClick = { onToggleStatus(player) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (player.status == "ACTIVE") CrimsonRed.copy(alpha = 0.2f) else EmeraldGreen.copy(alpha = 0.2f),
                                    contentColor = if (player.status == "ACTIVE") CrimsonRed else EmeraldGreen
                                ),
                                border = androidx.compose.foundation.BorderStroke(1.dp, if (player.status == "ACTIVE") CrimsonRed else EmeraldGreen),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(if (player.status == "ACTIVE") "DISABLE" else "ENABLE", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AdminGameAnalyticsTab(
    games: List<GameEntity>,
    transactions: List<com.example.data.local.entity.TransactionEntity>,
    analyticsReport: Map<String, Any>? = null
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "GAME PARTICIPATION & CONTEST ANALYTICS",
                style = MaterialTheme.typography.titleMedium,
                color = GoldLight,
                fontWeight = FontWeight.Bold
            )
        }

        if (analyticsReport != null) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard(
                        title = "TOTAL GAMES",
                        value = "${(analyticsReport["totalGames"] as? Number)?.toLong() ?: analyticsReport["totalGames"] ?: games.size}",
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        title = "OPEN GAMES",
                        value = "${(analyticsReport["openGames"] as? Number)?.toLong() ?: analyticsReport["openGames"] ?: 0}",
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard(
                        title = "TOTAL ENTRIES",
                        value = "${(analyticsReport["totalEntries"] as? Number)?.toLong() ?: analyticsReport["totalEntries"] ?: 0}",
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        title = "TOTAL STAKED",
                        value = "${(analyticsReport["totalStakedCoins"] as? Number)?.toLong() ?: analyticsReport["totalStakedCoins"] ?: 0}",
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard(
                        title = "REWARDS PAID",
                        value = "${(analyticsReport["totalRewardsPaid"] as? Number)?.toLong() ?: analyticsReport["totalRewardsPaid"] ?: 0}",
                        modifier = Modifier.weight(1f)
                    )
                    MetricCard(
                        title = "NET POOL",
                        value = "${(analyticsReport["netGamePool"] as? Number)?.toLong() ?: analyticsReport["netGamePool"] ?: 0}",
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        } else {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Syncing live analytics from server...",
                            color = TextSecondary,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }

        item {
            Text(
                text = "CONTEST DETAILS & MULTIPLIERS",
                style = MaterialTheme.typography.titleSmall,
                color = GoldPrimary,
                fontWeight = FontWeight.Bold
            )
        }

        items(games) { game ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(game.title, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 15.sp)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (game.status == "OPEN") EmeraldGreen.copy(alpha = 0.2f) else CrimsonRed.copy(alpha = 0.2f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(game.status, color = if (game.status == "OPEN") EmeraldGreen else CrimsonRed, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Category: ${game.category} • Multiplier: ${game.multiplier}x", color = GoldLight, fontSize = 12.sp)
                    Text("Stake Limits: ${game.minCoins} - ${game.maxCoins} coins", color = TextSecondary, fontSize = 11.sp)
                    if (game.winningOption != null) {
                        Text("Outcome: Winner [${game.winningOption}]", color = EmeraldGreen, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
fun AdminCoinsTab(
    admin: UserEntity,
    agents: List<UserEntity>,
    users: List<UserEntity>,
    onTransferCoins: () -> Unit,
    onDeductCoins: () -> Unit
) {
    val totalAgentCoins = agents.sumOf { it.balance }
    val totalUserCoins = users.sumOf { it.balance }
    val netCirculating = admin.balance + totalAgentCoins + totalUserCoins

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "COIN CIRCULATION & TREASURY VAULT",
                style = MaterialTheme.typography.titleMedium,
                color = GoldLight,
                fontWeight = FontWeight.Bold
            )
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                shape = RoundedCornerShape(16.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text("MASTER TREASURY BALANCE", fontSize = 11.sp, color = TextMuted, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = NumberFormat.getNumberInstance(Locale.US).format(admin.balance) + " COINS",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Black,
                        color = GoldPrimary
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = onTransferCoins,
                            colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = Color.Black),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("TRANSFER COINS", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        }
                        Button(
                            onClick = onDeductCoins,
                            colors = ButtonDefaults.buttonColors(containerColor = DarkBackground, contentColor = CrimsonRed),
                            border = androidx.compose.foundation.BorderStroke(1.dp, CrimsonRed),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("RECALL COINS", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricCard(
                    title = "AGENTS RESERVE",
                    value = NumberFormat.getNumberInstance(Locale.US).format(totalAgentCoins),
                    modifier = Modifier.weight(1f)
                )
                MetricCard(
                    title = "USERS RESERVE",
                    value = NumberFormat.getNumberInstance(Locale.US).format(totalUserCoins),
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item {
            MetricCard(
                title = "TOTAL CIRCULATING COINS (ENTIRE ECOSYSTEM)",
                value = NumberFormat.getNumberInstance(Locale.US).format(netCirculating),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun AdminReportsTab(
    reconciliationReport: Map<String, Any>?,
    securityDashboard: Map<String, Any>?,
    onRefresh: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "AUTHORITATIVE SYSTEM REPORTS",
                    style = MaterialTheme.typography.titleMedium,
                    color = GoldLight,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = GoldPrimary)
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("LEDGER RECONCILIATION AUDIT", fontWeight = FontWeight.Bold, color = GoldPrimary, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(10.dp))
                    if (reconciliationReport != null) {
                        Text("Status: ${reconciliationReport["status"] ?: "BALANCED_HEALTHY"}", color = EmeraldGreen, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text("Total Circulating Coins: ${reconciliationReport["totalCirculatingCoins"] ?: 0}", color = TextPrimary, fontSize = 12.sp)
                        Text("Total System Accounts: ${reconciliationReport["totalAccounts"] ?: 0}", color = TextPrimary, fontSize = 12.sp)
                        Text("Total Ledger Transactions: ${reconciliationReport["totalTransactions"] ?: 0}", color = TextPrimary, fontSize = 12.sp)
                        Text("Currency Model: ${reconciliationReport["currencyModel"] ?: "NON_MONETARY_VIRTUAL_COINS"}", color = TextSecondary, fontSize = 11.sp)
                    } else {
                        Text("Fetching authoritative report from server...", color = TextSecondary, fontSize = 12.sp)
                    }
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("SECURITY & ACTIVE SESSIONS", fontWeight = FontWeight.Bold, color = GoldPrimary, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(10.dp))
                    if (securityDashboard != null) {
                        Text("Active Bearer Sessions: ${securityDashboard["activeSessionsCount"] ?: 0}", color = EmeraldGreen, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        val recentEvents = securityDashboard["recentEvents"] as? List<*>
                        Text("Recent Security Events: ${recentEvents?.size ?: 0}", color = TextPrimary, fontSize = 12.sp)
                    } else {
                        Text("Connecting to security telemetry on server...", color = TextSecondary, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun AdminSettingsTab(
    admin: UserEntity,
    onChangePassword: () -> Unit,
    onSyncServer: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "SYSTEM SETTINGS & CLOUD CONNECTIVITY",
                style = MaterialTheme.typography.titleMedium,
                color = GoldLight,
                fontWeight = FontWeight.Bold
            )
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("AUTHORITATIVE CLOUD BACKEND", fontWeight = FontWeight.Bold, color = GoldPrimary, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Endpoint: https://mahakal-qo14.onrender.com", color = TextPrimary, fontSize = 12.sp)
                    Text("Database: PostgreSQL 17.6 on Supabase (SCRAM-SHA-256 over TLS)", color = TextSecondary, fontSize = 11.sp)
                    Text("Authority: Strict Server Authority (Room is client cache only)", color = EmeraldGreen, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = onSyncServer,
                        colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = Color.Black),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("FORCE SYNC ALL SERVER STATE", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("ADMIN SECURITY CREDENTIALS", fontWeight = FontWeight.Bold, color = GoldPrimary, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Logged in as @${admin.username} (${admin.fullName})", color = TextPrimary, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = onChangePassword,
                        colors = ButtonDefaults.buttonColors(containerColor = DarkBackground, contentColor = GoldPrimary),
                        border = androidx.compose.foundation.BorderStroke(1.dp, GoldPrimary),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("CHANGE ADMIN PASSWORD", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun UserDetailsDialog(
    user: UserEntity,
    onDismiss: () -> Unit,
    onResetPassword: ((String) -> Unit)? = null,
    onToggleStatus: (() -> Unit)? = null
) {
    var tempPassword by remember(user.id) { mutableStateOf("") }
    var showResetField by remember(user.id) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DarkSurfaceCard,
        title = { Text("${user.role} Account Details", color = GoldPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Full Name: ${user.fullName}", color = TextPrimary, fontWeight = FontWeight.Bold)
                Text("Username / Login ID: @${user.username}", color = TextSecondary, fontSize = 13.sp)
                Text("Account UUID: ${user.id}", color = TextMuted, fontSize = 11.sp)
                Text("Role: ${user.role}", color = GoldLight, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("Account Status: ${user.status}", color = if (user.status == "ACTIVE") EmeraldGreen else CrimsonRed, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text("Holding Balance: ${formatCoins(user.balance)}", color = GoldPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                if (user.agentId != null) {
                    Text("Parent Agent Node: ${user.agentId}", color = TextSecondary, fontSize = 12.sp)
                }
                if (onToggleStatus != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = {
                            onToggleStatus()
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (user.status == "ACTIVE") CrimsonRed.copy(alpha = 0.2f) else EmeraldGreen.copy(alpha = 0.2f),
                            contentColor = if (user.status == "ACTIVE") CrimsonRed else EmeraldGreen
                        ),
                        border = androidx.compose.foundation.BorderStroke(1.dp, if (user.status == "ACTIVE") CrimsonRed else EmeraldGreen),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (user.status == "ACTIVE") "DISABLE ACCOUNT" else "ENABLE ACCOUNT", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                if (onResetPassword != null) {
                    if (!showResetField) {
                        Button(
                            onClick = { showResetField = true },
                            colors = ButtonDefaults.buttonColors(containerColor = DarkBackground, contentColor = GoldLight),
                            border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("RESET PASSWORD", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        OutlinedTextField(
                            value = tempPassword,
                            onValueChange = { tempPassword = it },
                            label = { Text("New Temp Password (min 8 chars)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = GoldPrimary,
                                unfocusedBorderColor = BorderStroke,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            )
                        )
                        Button(
                            onClick = {
                                if (tempPassword.length >= 8) {
                                    onResetPassword(tempPassword)
                                    onDismiss()
                                }
                            },
                            enabled = tempPassword.length >= 8,
                            colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = Color.Black),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("CONFIRM RESET", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = GoldPrimary, contentColor = Color.Black)
            ) {
                Text("CLOSE", fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
fun AdminTransactionsTab(
    transactions: List<com.example.data.local.entity.TransactionEntity>
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                text = "FINANCIAL TRANSACTION LEDGER (${transactions.size})",
                style = MaterialTheme.typography.titleMedium,
                color = GoldLight,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Double-entry cryptographic ledger synchronized from backend PostgreSQL",
                color = TextSecondary,
                fontSize = 11.sp
            )
        }

        if (transactions.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
                ) {
                    Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text("No ledger transactions recorded yet.", color = TextSecondary, fontSize = 13.sp)
                    }
                }
            }
        } else {
            items(transactions) { tx ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                    shape = RoundedCornerShape(10.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tx.type.replace("_", " "),
                                fontWeight = FontWeight.Bold,
                                color = when (tx.type) {
                                    "MINT", "TREASURY_MINT" -> GoldPrimary
                                    "TRANSFER", "ADMIN_TO_AGENT", "ADMIN_TO_USER", "AGENT_TO_USER", "GAME_REFUND" -> EmeraldGreen
                                    "DEDUCT", "DEDUCTION", "GAME_ENTRY", "USER_GAME_ENTRY" -> CrimsonRed
                                    "USER_GAME_WIN", "GAME_REWARD" -> EmeraldGreen
                                    else -> Color.White
                                },
                                fontSize = 14.sp
                            )
                            Text("ID: ${tx.id.take(16)}...", color = TextSecondary, fontSize = 11.sp)
                            if (tx.description.isNotBlank()) {
                                Text("Note: ${tx.description}", color = TextMuted, fontSize = 11.sp)
                            }
                        }
                        val isDebit = tx.type in setOf("DEDUCT", "DEDUCTION", "GAME_ENTRY", "USER_GAME_ENTRY")
                        Text(
                            text = "${if (isDebit) "-" else "+"}${NumberFormat.getNumberInstance(Locale.US).format(tx.amount)} COINS",
                            fontWeight = FontWeight.Bold,
                            color = if (isDebit) CrimsonRed else GoldPrimary,
                            fontSize = 14.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AdminAuditLogsTab(
    logs: List<com.example.data.local.entity.AuditLogEntity>
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                text = "SECURITY & COMPLIANCE AUDIT LOGS (${logs.size})",
                style = MaterialTheme.typography.titleMedium,
                color = GoldLight,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Authoritative audit trail from GET /v1/admin/audit-logs",
                color = TextSecondary,
                fontSize = 11.sp
            )
        }

        if (logs.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
                ) {
                    Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text("No audit log events recorded yet.", color = TextSecondary, fontSize = 13.sp)
                    }
                }
            }
        } else {
            items(logs) { log ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                    shape = RoundedCornerShape(10.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(log.action, fontWeight = FontWeight.Bold, color = GoldLight, fontSize = 13.sp)
                            Text(log.actorRole, color = TextMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("Actor: ${log.actorId.take(16)}... | Target: ${log.targetId.take(16)}...", color = TextSecondary, fontSize = 11.sp)
                        if (log.details.isNotBlank()) {
                            Text("Details: ${log.details}", color = TextMuted, fontSize = 10.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AdminProfileTab(
    admin: UserEntity,
    onLogout: () -> Unit,
    onChangePassword: () -> Unit,
    onSyncServer: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                shape = RoundedCornerShape(16.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, GoldPrimary)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(GoldPrimary.copy(alpha = 0.2f))
                            .border(2.dp, GoldPrimary, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = GoldPrimary, modifier = Modifier.size(32.dp))
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(admin.fullName, fontWeight = FontWeight.Black, fontSize = 18.sp, color = Color.White)
                    Text("@${admin.username}", color = GoldLight, fontSize = 13.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(GoldPrimary)
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    ) {
                        Text("PLATFORM ROOT ADMINISTRATOR", color = Color.Black, fontWeight = FontWeight.Black, fontSize = 10.sp)
                    }
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = DarkSurfaceCard),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("AUTHORITATIVE CREDENTIALS", fontWeight = FontWeight.Bold, color = GoldLight, fontSize = 13.sp)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Account UUID", color = TextSecondary, fontSize = 12.sp)
                        Text(admin.id.take(16) + "...", color = TextPrimary, fontSize = 11.sp)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Account Status", color = TextSecondary, fontSize = 12.sp)
                        Text(admin.status, color = EmeraldGreen, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Authoritative Backend", color = TextSecondary, fontSize = 12.sp)
                        Text("PostgreSQL on Render", color = GoldPrimary, fontSize = 12.sp)
                    }
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onSyncServer,
                    colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceCard, contentColor = GoldPrimary),
                    border = androidx.compose.foundation.BorderStroke(1.dp, GoldPrimary),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("SYNC DATA", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = onChangePassword,
                    colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceCard, contentColor = TextPrimary),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BorderStroke),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("PASSWORD", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        item {
            Button(
                onClick = onLogout,
                colors = ButtonDefaults.buttonColors(containerColor = CrimsonRed, contentColor = Color.White),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("admin_logout_button")
            ) {
                Icon(Icons.Default.ExitToApp, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("LOGOUT SECURELY", fontWeight = FontWeight.Black, fontSize = 14.sp)
            }
        }
    }
}
