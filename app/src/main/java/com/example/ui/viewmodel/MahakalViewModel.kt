package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.GameEntity
import com.example.data.local.entity.GameEntryEntity
import com.example.data.local.entity.NotificationEntity
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.UserEntity
import com.example.data.repository.MahakalRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MahakalViewModel(private val repository: MahakalRepository) : ViewModel() {

    private val _currentUser = MutableStateFlow<UserEntity?>(null)
    val currentUser: StateFlow<UserEntity?> = _currentUser.asStateFlow()

    private val _mustChangePassword = MutableStateFlow(false)
    val mustChangePassword: StateFlow<Boolean> = _mustChangePassword.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _loginError = MutableStateFlow<String?>(null)
    val loginError: StateFlow<String?> = _loginError.asStateFlow()

    private val _snackbarMessage = MutableSharedFlow<String>()
    val snackbarMessage = _snackbarMessage.asSharedFlow()

    private val _activeTab = MutableStateFlow("HOME")
    val activeTab: StateFlow<String> = _activeTab.asStateFlow()

    private val _reconciliationReport = MutableStateFlow<Map<String, Any>?>(null)
    val reconciliationReport: StateFlow<Map<String, Any>?> = _reconciliationReport.asStateFlow()

    private val _analyticsReport = MutableStateFlow<Map<String, Any>?>(null)
    val analyticsReport: StateFlow<Map<String, Any>?> = _analyticsReport.asStateFlow()

    private val _securityDashboard = MutableStateFlow<Map<String, Any>?>(null)
    val securityDashboard: StateFlow<Map<String, Any>?> = _securityDashboard.asStateFlow()

    init {
        viewModelScope.launch {
            repository.bootstrapInitialData()
            _isLoading.value = true
            try {
                val sessionUser = repository.validateSession()
                _currentUser.value = sessionUser
                _mustChangePassword.value = sessionUser != null && repository.isPasswordChangeRequired()
                if (sessionUser != null) {
                    refreshCurrentUser()
                    syncFromBackend(sessionUser.role)
                }
            } catch (_: Exception) {
                _currentUser.value = null
                _mustChangePassword.value = false
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun setTab(tab: String) {
        _activeTab.value = tab
    }

    fun syncFromBackend(role: String? = null) {
        val userRole = role ?: _currentUser.value?.role ?: return
        viewModelScope.launch {
            repository.syncServerData(userRole)
            if (userRole == "ADMIN") {
                val repRes = repository.getReconciliationReport()
                if (repRes.isSuccess) {
                    _reconciliationReport.value = repRes.getOrNull()
                }
                val analyticsRes = repository.getAdminAnalytics()
                if (analyticsRes.isSuccess) {
                    _analyticsReport.value = analyticsRes.getOrNull()
                }
                val secRes = repository.getSecurityDashboard()
                if (secRes.isSuccess) {
                    _securityDashboard.value = secRes.getOrNull()
                }
            }
            refreshCurrentUser()
        }
    }

    fun login(username: String, pass: String) {
        val trimmedUser = username.trim()
        if (trimmedUser.isBlank() || pass.isBlank()) {
            viewModelScope.launch {
                _snackbarMessage.emit("Username and password are required")
            }
            return
        }

        _loginError.value = null
        _isLoading.value = true
        viewModelScope.launch {
            try {
                val user = repository.authenticate(trimmedUser, pass)
                if (user != null) {
                    _currentUser.value = user
                    _mustChangePassword.value = repository.isPasswordChangeRequired()
                    _activeTab.value = "HOME"
                    _snackbarMessage.emit("Welcome, ${user.fullName}")
                    refreshCurrentUser()
                    syncFromBackend(user.role)
                } else {
                    _loginError.value = "Invalid ID or password."
                    _snackbarMessage.emit(_loginError.value!!)
                }
            } catch (e: Exception) {
                val message = e.message?.takeIf { it.isNotBlank() }
                    ?: "Could not reach the login service. Check your internet connection and try again."
                _loginError.value = message
                _snackbarMessage.emit(message)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            repository.logout()
            _currentUser.value = null
            _mustChangePassword.value = false
            _activeTab.value = "HOME"
            _reconciliationReport.value = null
            _analyticsReport.value = null
            _securityDashboard.value = null
            _snackbarMessage.emit("Logged out securely")
        }
    }

    fun refreshCurrentUser() {
        val user = _currentUser.value ?: return
        viewModelScope.launch {
            val updated = repository.getUserById(user.id)
            if (updated != null) {
                _currentUser.value = updated
            }
        }
    }

    // Admin streams
    val allAgents: StateFlow<List<UserEntity>> = repository.getAllAgents()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allUsers: StateFlow<List<UserEntity>> = repository.getAllUsers()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allAccounts: StateFlow<List<UserEntity>> = repository.getAllAccounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Agent Downline users stream
    val agentUsers: StateFlow<List<UserEntity>> = _currentUser.flatMapLatest { user ->
        if (user != null && user.role == "AGENT") {
            repository.getUsersByAgent(user.id)
        } else {
            flowOf(emptyList())
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Games streams
    val allGames: StateFlow<List<GameEntity>> = repository.getAllGames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeGames: StateFlow<List<GameEntity>> = repository.getActiveGames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // User entries
    val userEntries: StateFlow<List<GameEntryEntity>> = _currentUser.flatMapLatest { user ->
        if (user != null) {
            repository.getEntriesByUser(user.id)
        } else {
            flowOf(emptyList())
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentEntries: StateFlow<List<GameEntryEntity>> = repository.getAllRecentEntries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Ledger / Transactions
    val allTransactions: StateFlow<List<TransactionEntity>> = repository.getAllTransactions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val userTransactions: StateFlow<List<TransactionEntity>> = _currentUser.flatMapLatest { user ->
        if (user != null) {
            if (user.role == "ADMIN") {
                repository.getAllTransactions()
            } else if (user.role == "AGENT") {
                repository.getTransactionsForAgent(user.id)
            } else {
                repository.getTransactionsForUser(user.id)
            }
        } else {
            flowOf(emptyList())
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allAuditLogs: StateFlow<List<AuditLogEntity>> = repository.getAllAuditLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val userNotifications: StateFlow<List<NotificationEntity>> = _currentUser.flatMapLatest { user ->
        if (user != null) {
            repository.getNotificationsForUser(user.id)
        } else {
            flowOf(emptyList())
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Admin / Agent Actions
    fun createAgent(username: String, fullName: String, initialCoins: Long, password: String = "") {
        val admin = _currentUser.value ?: return
        if (admin.role != "ADMIN") return
        viewModelScope.launch {
            val res = repository.createAgent(username, fullName, initialCoins, password, actor = admin)
            if (res.isSuccess) {
                _snackbarMessage.emit("Agent $fullName appointed with $initialCoins coins")
                syncFromBackend("ADMIN")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to create agent")
            }
        }
    }

    fun toggleAgentStatus(agent: UserEntity) {
        val admin = _currentUser.value ?: return
        if (admin.role != "ADMIN") return
        val newStatus = if (agent.status == "ACTIVE") "DISABLED" else "ACTIVE"
        viewModelScope.launch {
            val res = repository.toggleAgentStatus(agent.id, newStatus)
            if (res.isSuccess) {
                _snackbarMessage.emit("Agent status updated to $newStatus")
                syncFromBackend("ADMIN")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to update agent status")
            }
        }
    }

    fun createUserUnderAgent(username: String, fullName: String, initialCoins: Long, password: String = "") {
        val agent = _currentUser.value ?: return
        if (agent.role != "AGENT") return
        viewModelScope.launch {
            val res = repository.createUserUnderAgent(agent.id, username, fullName, initialCoins, password, actor = agent)
            if (res.isSuccess) {
                _snackbarMessage.emit("Player $fullName onboarded successfully")
                syncFromBackend("AGENT")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to onboard player")
            }
        }
    }

    fun transferCoins(recipientId: String, amount: Long, notes: String) {
        val actor = _currentUser.value ?: return
        if (actor.role !in listOf("ADMIN", "AGENT")) {
            viewModelScope.launch {
                _snackbarMessage.emit("Only Administrators and Agents can transfer coins")
            }
            return
        }
        viewModelScope.launch {
            val res = repository.transferCoins(actor, recipientId, amount, notes)
            if (res.isSuccess) {
                _snackbarMessage.emit("Successfully transferred $amount coins")
                syncFromBackend(actor.role)
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Transfer failed")
            }
        }
    }

    fun deductCoins(targetUserId: String, amount: Long, reason: String) {
        val actor = _currentUser.value ?: return
        if (actor.role !in listOf("ADMIN", "AGENT")) {
            viewModelScope.launch {
                _snackbarMessage.emit("Only Administrators and Agents can deduct coins")
            }
            return
        }
        viewModelScope.launch {
            val res = repository.deductCoins(actor, targetUserId, amount, reason)
            if (res.isSuccess) {
                _snackbarMessage.emit("Successfully deducted $amount coins")
                syncFromBackend(actor.role)
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Deduction failed")
            }
        }
    }

    fun changePassword(oldPass: String, newPass: String) {
        viewModelScope.launch {
            val res = repository.changePassword(oldPass, newPass)
            if (res.isSuccess) {
                _mustChangePassword.value = false
                _snackbarMessage.emit("Password changed successfully")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to change password")
            }
        }
    }

    fun mintTreasuryCoins(amount: Long) {
        val admin = _currentUser.value ?: return
        if (admin.role != "ADMIN") return
        viewModelScope.launch {
            val res = repository.mintTreasuryCoins(admin, amount)
            if (res.isSuccess) {
                _snackbarMessage.emit("Minted $amount coins into platform treasury")
                refreshCurrentUser()
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Minting is disabled on production backend")
            }
        }
    }

    fun toggleUserStatus(targetUserId: String, newStatus: String) {
        val actor = _currentUser.value ?: return
        if (actor.role != "ADMIN") return
        viewModelScope.launch {
            val res = repository.toggleUserStatus(actor, targetUserId, newStatus)
            if (res.isSuccess) {
                _snackbarMessage.emit("Status updated to $newStatus")
                syncFromBackend("ADMIN")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to update status")
            }
        }
    }

    // Game Actions
    fun createGame(title: String, category: String, minCoins: Long, maxCoins: Long, multiplier: Double) {
        createCustomGame(title, category, minCoins, maxCoins, multiplier, "")
    }

    fun createCustomGame(
        title: String,
        category: String,
        minCoins: Long,
        maxCoins: Long,
        multiplier: Double,
        apiLink: String
    ) {
        val admin = _currentUser.value ?: return
        if (admin.role != "ADMIN") return
        viewModelScope.launch {
            val res = repository.createGame(admin, title, category, minCoins, maxCoins, multiplier, apiLink)
            if (res.isSuccess) {
                _snackbarMessage.emit("Game '$title' published successfully")
                syncFromBackend("ADMIN")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to publish game")
            }
        }
    }

    fun editGame(
        gameId: String,
        title: String,
        category: String,
        minCoins: Long,
        maxCoins: Long,
        multiplier: Double,
        apiLink: String
    ) {
        val admin = _currentUser.value ?: return
        if (admin.role != "ADMIN") return
        viewModelScope.launch {
            val res = repository.editGame(admin, gameId, title, category, minCoins, maxCoins, multiplier, apiLink)
            if (res.isSuccess) {
                _snackbarMessage.emit("Game '$title' updated successfully")
                syncFromBackend("ADMIN")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to update game")
            }
        }
    }

    fun toggleGameStatus(gameId: String, newStatus: String) {
        val admin = _currentUser.value ?: return
        if (admin.role != "ADMIN") return
        viewModelScope.launch {
            val res = repository.toggleGameStatus(admin, gameId, newStatus)
            if (res.isSuccess) {
                _snackbarMessage.emit("Game status updated to $newStatus")
                syncFromBackend("ADMIN")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to toggle game status")
            }
        }
    }

    fun configureGameApi(gameId: String, apiLink: String) {
        val admin = _currentUser.value ?: return
        if (admin.role != "ADMIN") return
        viewModelScope.launch {
            val res = repository.configureGameApi(admin, gameId, apiLink)
            if (res.isSuccess) {
                _snackbarMessage.emit("Game API configured successfully")
                syncFromBackend("ADMIN")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to configure API")
            }
        }
    }

    fun placeGameEntry(gameId: String, option: String, coins: Long, optionId: String? = null) {
        val user = _currentUser.value ?: return
        viewModelScope.launch {
            val res = repository.placeGameEntry(user, gameId, option, coins, optionId)
            if (res.isSuccess) {
                _snackbarMessage.emit("Entry of $coins coins placed on [$option]!")
                syncFromBackend(user.role)
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Entry failed")
            }
        }
    }

    fun finalizeGameResult(gameId: String, winningOption: String) {
        val admin = _currentUser.value ?: return
        if (admin.role != "ADMIN") return
        viewModelScope.launch {
            val res = repository.finalizeGameResult(admin, gameId, winningOption)
            if (res.isSuccess) {
                _snackbarMessage.emit("Game settled! Winner: [$winningOption]. Rewards distributed.")
                syncFromBackend("ADMIN")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to finalize game result")
            }
        }
    }

    fun cancelGame(gameId: String, reason: String) {
        val admin = _currentUser.value ?: return
        if (admin.role != "ADMIN") return
        viewModelScope.launch {
            val res = repository.cancelGame(admin, gameId, reason)
            if (res.isSuccess) {
                _snackbarMessage.emit("Game cancelled and entries refunded.")
                syncFromBackend("ADMIN")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to cancel game")
            }
        }
    }

    private val _selectedGameEntries = MutableStateFlow<List<Map<String, Any>>>(emptyList())
    val selectedGameEntries: StateFlow<List<Map<String, Any>>> = _selectedGameEntries.asStateFlow()

    fun markNotificationRead(id: String) {
        viewModelScope.launch {
            val res = repository.markNotificationRead(id)
            if (res.isFailure) {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to update notification")
            }
        }
    }

    fun resetAccountPassword(targetAccountId: String, newPassword: String) {
        val actor = _currentUser.value ?: return
        viewModelScope.launch {
            val res = when (actor.role) {
                "ADMIN" -> repository.adminResetPassword(targetAccountId, newPassword)
                "AGENT" -> repository.agentResetUserPassword(targetAccountId, newPassword)
                else -> Result.failure(Exception("Not authorized to reset passwords"))
            }
            if (res.isSuccess) {
                _snackbarMessage.emit("Password reset! User must change it on next sign-in.")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to reset password")
            }
        }
    }

    fun agentToggleUserStatus(targetUser: UserEntity) {
        val actor = _currentUser.value ?: return
        if (actor.role != "AGENT") return
        val newStatus = if (targetUser.status == "ACTIVE") "DISABLED" else "ACTIVE"
        viewModelScope.launch {
            val res = repository.agentUpdateUserStatus(targetUser.id, newStatus)
            if (res.isSuccess) {
                _snackbarMessage.emit("Player status updated to $newStatus")
                syncFromBackend("AGENT")
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to update player status")
            }
        }
    }

    fun loadGameEntries(gameId: String) {
        val actor = _currentUser.value ?: return
        if (actor.role != "ADMIN") return
        viewModelScope.launch {
            _selectedGameEntries.value = emptyList()
            val res = repository.getAdminGameEntries(gameId)
            if (res.isSuccess) {
                _selectedGameEntries.value = res.getOrNull().orEmpty()
            } else {
                _snackbarMessage.emit(res.exceptionOrNull()?.message ?: "Failed to load entries")
            }
        }
    }

    class Factory(private val repository: MahakalRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MahakalViewModel(repository) as T
        }
    }
}
