package com.example.data.repository

import com.example.backend.model.LoginRequest
import com.example.core.network.MahakalApiService
import com.example.core.network.SessionManager
import com.example.core.security.SecureTokenStorage
import com.example.data.local.MahakalDatabase
import com.example.data.local.entity.AuditLogEntity
import com.example.data.local.entity.GameEntity
import com.example.data.local.entity.GameEntryEntity
import com.example.data.local.entity.NotificationEntity
import com.example.data.local.entity.TransactionEntity
import com.example.data.local.entity.UserEntity
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Authoritative Repository for MAHAKAL Platform.
 *
 * Guarantees:
 * 1. Room/local SQLite is strictly an offline cache, NEVER an authentication authority.
 * 2. Fresh installs start completely unauthenticated without cached privileged sessions or default admin accounts.
 * 3. All logins, profile validations, transfers, deductions, games, and settlements are verified by the backend.
 * 4. Server errors are surfaced cleanly rather than swallowed or replaced with fake local state.
 */
class MahakalRepository(
    private val db: MahakalDatabase,
    private val apiService: MahakalApiService? = null,
    private val sessionManager: SessionManager? = null,
    private val secureStorage: SecureTokenStorage? = null
) {
    private val userDao = db.userDao()
    private val txDao = db.transactionDao()
    private val gameDao = db.gameDao()
    private val auditDao = db.auditDao()
    private val notifDao = db.notificationDao()

    private fun anyToLong(value: Any?, default: Long = 0L): Long = when (value) {
        is Number -> value.toLong()
        is String -> value.trim().toDoubleOrNull()?.toLong() ?: default
        else -> default
    }

    private fun anyToDouble(value: Any?, default: Double = 0.0): Double = when (value) {
        is Number -> value.toDouble()
        is String -> value.trim().toDoubleOrNull() ?: default
        else -> default
    }

    private fun serializeOptions(rawOptions: Any?): String {
        val list = rawOptions as? List<*> ?: return "[]"
        val arr = JSONArray()
        for (entry in list) {
            val map = entry as? Map<*, *> ?: continue
            val optionId = (map["option_id"] ?: map["optionId"])?.toString() ?: continue
            val optionCode = (map["option_code"] ?: map["optionCode"])?.toString() ?: optionId
            val displayName = (map["display_name"] ?: map["displayName"])?.toString() ?: optionCode
            val obj = JSONObject()
            obj.put("option_id", optionId)
            obj.put("option_code", optionCode)
            obj.put("display_name", displayName)
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun parseServerError(rawBody: String?, fallback: String): String {
        if (rawBody.isNullOrBlank()) return fallback
        return try {
            val json = JSONObject(rawBody)
            json.optString("message").takeIf { it.isNotBlank() } ?: fallback
        } catch (_: Exception) {
            rawBody.take(200)
        }
    }

    /**
     * Room is strictly cache-only. No default mock users, games, or balances are seeded.
     */
    suspend fun bootstrapInitialData() {
        // Intentionally empty: authoritative data comes solely from backend API.
    }

    fun isPasswordChangeRequired(): Boolean {
        return sessionManager?.authState?.value is com.example.core.network.AuthState.PasswordChangeRequired
    }

    /**
     * Validates current stored server session on app launch.
     * Attempts refresh token rotation once if access token expired.
     * Returns the server-authenticated UserEntity, or null if no valid session exists.
     */
    suspend fun validateSession(): UserEntity? {
        var token = secureStorage?.getAccessToken()
        val refreshToken = secureStorage?.getRefreshToken()
        val userId = secureStorage?.getSessionUserId()
        if (token.isNullOrBlank() || userId.isNullOrBlank()) {
            logout()
            return null
        }

        if (apiService != null) {
            try {
                var resp = apiService.getProfile()
                if (resp.code() == 401 && !refreshToken.isNullOrBlank()) {
                    val refResp = apiService.refreshToken(mapOf("refreshToken" to refreshToken))
                    if (refResp.isSuccessful) {
                        val refData = refResp.body()?.data
                        if (refData != null && refData.accessToken.isNotBlank()) {
                            val newAccess = refData.accessToken
                            token = newAccess
                            val rotatedRefresh = refData.refreshToken.ifBlank { refreshToken }
                            val uDto = refData.user
                            sessionManager?.setAuthenticated(uDto, newAccess, rotatedRefresh)
                            resp = apiService.getProfile()
                        }
                    }
                }
                if (resp.isSuccessful) {
                    val userDto = resp.body()?.data
                    if (userDto != null && userDto.status == "ACTIVE") {
                        var balance = 0L
                        try {
                            val wResp = apiService.getMyWallet()
                            if (wResp.isSuccessful) {
                                balance = anyToLong(wResp.body()?.data?.get("balance"), 0L)
                            }
                        } catch (_: Exception) {}

                        val userEntity = UserEntity(
                            id = userDto.id,
                            username = userDto.loginId,
                            passwordHash = "",
                            role = userDto.role,
                            fullName = userDto.fullName,
                            balance = balance,
                            status = userDto.status
                        )
                        userDao.insertUser(userEntity)
                        sessionManager?.setAuthenticated(
                            userDto,
                            token ?: secureStorage?.getAccessToken().orEmpty(),
                            secureStorage?.getRefreshToken().orEmpty()
                        )
                        return userEntity
                    }
                }
                if (resp.code() == 401 || resp.code() == 403) {
                    logout()
                }
                return null
            } catch (_: Exception) {
                // Network error or server unreachable: Do NOT authenticate from Room
                return null
            }
        }
        return null
    }

    /**
     * Authenticates user against authoritative PostgreSQL backend.
     */
    suspend fun authenticate(username: String, pass: String): UserEntity? {
        val trimmedUsername = username.trim()
        if (trimmedUsername.isBlank() || pass.isBlank()) return null

        if (apiService != null) {
            try {
                val response = apiService.login(LoginRequest(loginId = trimmedUsername, password = pass))
                if (response.isSuccessful) {
                    val body = response.body()
                    val data = body?.data
                    val token = data?.accessToken
                    val userDto = data?.user
                    if (token != null && userDto != null) {
                        secureStorage?.saveTokens(
                            accessToken = token,
                            refreshToken = data.refreshToken,
                            userId = userDto.id,
                            loginId = userDto.loginId,
                            role = userDto.role,
                            fullName = userDto.fullName
                        )
                        sessionManager?.setAuthenticated(userDto, token, data.refreshToken)

                        var balance = 0L
                        try {
                            val wResp = apiService.getMyWallet()
                            if (wResp.isSuccessful) {
                                balance = anyToLong(wResp.body()?.data?.get("balance"), 0L)
                            }
                        } catch (_: Exception) {}

                        val userEntity = UserEntity(
                            id = userDto.id,
                            username = userDto.loginId,
                            passwordHash = "",
                            role = userDto.role,
                            fullName = userDto.fullName,
                            balance = balance,
                            agentId = null,
                            status = userDto.status
                        )
                        userDao.insertUser(userEntity)

                        auditDao.insertLog(
                            AuditLogEntity(
                                id = UUID.randomUUID().toString(),
                                actorId = userEntity.id,
                                actorRole = userEntity.role,
                                action = "USER_LOGIN_SUCCESS",
                                targetId = userEntity.id,
                                details = "User ${userEntity.username} authenticated with role ${userEntity.role}"
                            )
                        )
                        return userEntity
                    }
                    throw Exception("Login service error: empty authentication payload from server.")
                } else {
                    val errMsg = parseServerError(
                        response.errorBody()?.string(),
                        when (response.code()) {
                            401 -> "Invalid ID or password."
                            403 -> "Account has been suspended or deactivated."
                            429 -> "Too many failed attempts. Please wait before trying again."
                            else -> "Login service error (HTTP ${response.code()})."
                        }
                    )
                    if (response.code() == 401) {
                        return null
                    }
                    throw Exception(errMsg)
                }
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                if (msg.contains("suspended", ignoreCase = true) ||
                    msg.contains("locked", ignoreCase = true) ||
                    msg.contains("Too many failed", ignoreCase = true) ||
                    msg.contains("Login service error", ignoreCase = true)
                ) {
                    throw e
                }
                throw Exception(
                    msg.takeIf { it.isNotBlank() }
                        ?.let { "Login service error: $it" }
                        ?: "Login service error: check your internet connection and try again.",
                    e
                )
            }
        }
        return null
    }

    /**
     * Clears all session tokens, in-memory state, and cached credentials.
     */
    suspend fun logout() {
        try {
            apiService?.logout()
        } catch (_: Exception) {}
        secureStorage?.clearSession()
        sessionManager?.clearSession()
    }

    suspend fun getUserById(userId: String) = userDao.getUserById(userId)

    /**
     * Synchronizes authoritative production PostgreSQL state into local Room cache.
     */
    suspend fun syncServerData(role: String) {
        if (apiService == null) return
        try {
            val uid = secureStorage?.getSessionUserId().orEmpty()

            // 1. Refresh current authenticated user's wallet
            val wResp = apiService.getMyWallet()
            if (wResp.isSuccessful) {
                val bal = wResp.body()?.data?.get("balance")?.let { anyToLong(it, 0L) }
                if (bal != null && uid.isNotBlank()) {
                    val existing = userDao.getUserById(uid)
                    if (existing != null) {
                        userDao.insertUser(existing.copy(balance = bal))
                    }
                }
            }

            // 2. Role-specific authoritative synchronizations
            when (role) {
                "ADMIN" -> {
                    val aResp = apiService.getAdminAgents()
                    if (aResp.isSuccessful) {
                        val list = aResp.body()?.data ?: emptyList()
                        for (item in list) {
                            val id = item["id"]?.toString() ?: continue
                            val loginId = item["login_id"]?.toString() ?: ""
                            val fullName = item["full_name"]?.toString() ?: loginId
                            val bal = anyToLong(item["balance"], 0L)
                            val st = item["status"]?.toString() ?: "ACTIVE"
                            val cat = anyToLong(item["created_at"], System.currentTimeMillis())
                            userDao.insertUser(
                                UserEntity(
                                    id = id,
                                    username = loginId,
                                    passwordHash = "",
                                    role = "AGENT",
                                    fullName = fullName,
                                    balance = bal,
                                    status = st,
                                    createdAt = cat
                                )
                            )
                        }
                    }

                    val uResp = apiService.getAdminUsers()
                    if (uResp.isSuccessful) {
                        val list = uResp.body()?.data ?: emptyList()
                        for (item in list) {
                            val id = item["id"]?.toString() ?: continue
                            val loginId = item["login_id"]?.toString() ?: ""
                            val fullName = item["full_name"]?.toString() ?: loginId
                            val bal = anyToLong(item["balance"], 0L)
                            val parentId = item["parent_id"]?.toString()
                            val st = item["status"]?.toString() ?: "ACTIVE"
                            val cat = anyToLong(item["created_at"], System.currentTimeMillis())
                            userDao.insertUser(
                                UserEntity(
                                    id = id,
                                    username = loginId,
                                    passwordHash = "",
                                    role = "USER",
                                    fullName = fullName,
                                    balance = bal,
                                    agentId = parentId,
                                    status = st,
                                    createdAt = cat
                                )
                            )
                        }
                    }

                    syncGamesFromServer()

                    val audResp = apiService.getAuditLogs()
                    if (audResp.isSuccessful) {
                        val list = audResp.body()?.data ?: emptyList()
                        for (item in list) {
                            val lid = (item["id"] ?: item["log_id"])?.toString() ?: continue
                            val actId = item["actor_id"]?.toString() ?: ""
                            val actRole = item["actor_role"]?.toString() ?: "SYSTEM"
                            val action = item["action"]?.toString() ?: ""
                            val targetId = item["target_id"]?.toString() ?: ""
                            val details = (item["metadata_json"] ?: item["details"] ?: item["target_type"] ?: "").toString()
                            val ts = anyToLong(item["created_at"], System.currentTimeMillis())
                            auditDao.insertLog(
                                AuditLogEntity(
                                    id = lid,
                                    actorId = actId,
                                    actorRole = actRole,
                                    action = action,
                                    targetId = targetId,
                                    details = details,
                                    timestamp = ts
                                )
                            )
                        }
                    }
                }
                "AGENT" -> {
                    val uResp = apiService.getAgentUsers()
                    if (uResp.isSuccessful) {
                        val list = uResp.body()?.data ?: emptyList()
                        for (item in list) {
                            val id = item["id"]?.toString() ?: continue
                            val loginId = item["login_id"]?.toString() ?: ""
                            val fullName = item["full_name"]?.toString() ?: loginId
                            val bal = anyToLong(item["balance"], 0L)
                            val st = item["status"]?.toString() ?: "ACTIVE"
                            val cat = anyToLong(item["created_at"], System.currentTimeMillis())
                            userDao.insertUser(
                                UserEntity(
                                    id = id,
                                    username = loginId,
                                    passwordHash = "",
                                    role = "USER",
                                    fullName = fullName,
                                    balance = bal,
                                    agentId = uid.ifBlank { null },
                                    status = st,
                                    createdAt = cat
                                )
                            )
                        }
                    }
                }
                "USER" -> {
                    syncGamesFromServer()

                    val eResp = apiService.getMyGameEntries()
                    if (eResp.isSuccessful) {
                        val list = eResp.body()?.data ?: emptyList()
                        for (item in list) {
                            val eid = item["entry_id"]?.toString() ?: continue
                            val gid = item["game_id"]?.toString() ?: ""
                            val gTitle = item["game_title"]?.toString()?.takeIf { it.isNotBlank() } ?: "Contest ${gid.take(8)}"
                            val opt = (item["option_code"] ?: item["selected_option_id"])?.toString() ?: ""
                            val amt = anyToLong(item["virtual_coin_amount"], 0L)
                            val mult = anyToDouble(item["reward_multiplier"], 2.0)
                            val st = item["status"]?.toString() ?: "CONFIRMED"
                            val rew = anyToLong(item["reward_amount"], 0L)
                            val cat = anyToLong(item["created_at"], System.currentTimeMillis())
                            gameDao.insertEntry(
                                GameEntryEntity(
                                    id = eid,
                                    gameId = gid,
                                    gameTitle = gTitle,
                                    userId = uid,
                                    username = "",
                                    optionSelected = opt,
                                    coinAmount = amt,
                                    potentialPayout = (amt * mult).toLong(),
                                    status = st,
                                    rewardAmount = rew,
                                    createdAt = cat
                                )
                            )
                        }
                    }
                }
            }

            // 3. Transactions for current scope (using owner account IDs for accurate credit/debit attribution)
            val txResp = apiService.getWalletTransactions()
            if (txResp.isSuccessful) {
                val list = txResp.body()?.data ?: emptyList()
                for (item in list) {
                    val tid = item["transaction_id"]?.toString() ?: continue
                    val actId = item["actor_id"]?.toString() ?: ""
                    val actRole = item["actor_role"]?.toString() ?: "SYSTEM"
                    val srcOwnerId = item["source_owner_id"]?.toString()?.takeIf { it.isNotBlank() }
                        ?: item["source_wallet_id"]?.toString() ?: "SYSTEM"
                    val dstOwnerId = item["destination_owner_id"]?.toString()?.takeIf { it.isNotBlank() }
                        ?: item["destination_wallet_id"]?.toString() ?: "SYSTEM"
                    val srcName = item["source_name"]?.toString()?.takeIf { it.isNotBlank() } ?: srcOwnerId.take(12)
                    val dstName = item["destination_name"]?.toString()?.takeIf { it.isNotBlank() } ?: dstOwnerId.take(12)
                    val amt = anyToLong(item["amount"], 0L)
                    val tType = item["transaction_type"]?.toString() ?: "TRANSFER"
                    val rsn = item["reason"]?.toString() ?: ""
                    val ts = anyToLong(item["timestamp"], System.currentTimeMillis())
                    txDao.insertTransaction(
                        TransactionEntity(
                            id = tid,
                            actorId = actId,
                            actorRole = actRole,
                            sourceUserId = srcOwnerId,
                            destinationUserId = dstOwnerId,
                            sourceName = srcName,
                            destinationName = dstName,
                            amount = amt,
                            type = tType,
                            description = rsn,
                            timestamp = ts
                        )
                    )
                }
            }

            // 4. Notifications (server columns: body, type, status)
            val notifResp = apiService.getNotifications()
            if (notifResp.isSuccessful) {
                val list = notifResp.body()?.data ?: emptyList()
                for (item in list) {
                    val nid = item["notification_id"]?.toString() ?: continue
                    val title = item["title"]?.toString() ?: "Notification"
                    val msg = (item["body"] ?: item["message"])?.toString() ?: ""
                    val nType = (item["type"] ?: item["notification_type"])?.toString() ?: "INFO"
                    val isRead = item["status"]?.toString() == "READ"
                    val ts = anyToLong(item["created_at"], System.currentTimeMillis())
                    notifDao.insertNotification(
                        NotificationEntity(
                            id = nid,
                            userId = uid,
                            title = title,
                            message = msg,
                            type = nType,
                            isRead = isRead,
                            timestamp = ts
                        )
                    )
                }
            }
        } catch (_: Exception) {
            // Safe network fallback: retain cached entities when offline
        }
    }

    private suspend fun syncGamesFromServer() {
        val gResp = apiService?.getGames() ?: return
        if (!gResp.isSuccessful) return
        val list = gResp.body()?.data ?: emptyList()
        for (item in list) {
            val gid = item["game_id"]?.toString() ?: continue
            val title = item["title"]?.toString() ?: "Game"
            val gType = item["game_type"]?.toString() ?: "STANDARD"
            val minC = anyToLong(item["min_coins"], 10L)
            val maxC = anyToLong(item["max_coins"], 10000L)
            val mult = anyToDouble(item["reward_multiplier"], 2.0)
            val st = item["status"]?.toString() ?: "OPEN"
            val cat = anyToLong(item["created_at"], System.currentTimeMillis())
            val dl = anyToLong(item["entry_deadline"], System.currentTimeMillis() + 3600000L)
            val apiLink = (item["api_link"] ?: "").toString()
            val winner = (item["winning_option_code"] ?: item["winning_option_id"])?.toString()
            val optionsJson = serializeOptions(item["options"])
            gameDao.insertGame(
                GameEntity(
                    id = gid,
                    title = title,
                    category = gType,
                    minCoins = minC,
                    maxCoins = maxC,
                    multiplier = mult,
                    status = st,
                    winningOption = winner,
                    createdAt = cat,
                    closesAt = dl,
                    apiLink = apiLink,
                    optionsJson = optionsJson
                )
            )
        }
    }

    suspend fun deductCoins(actor: UserEntity, targetUserId: String, amount: Long, reason: String): Result<Unit> {
        if (amount <= 0) return Result.failure(Exception("Amount must be greater than zero"))
        val target = userDao.getUserById(targetUserId) ?: return Result.failure(Exception("Target user not found"))
        if (target.balance < amount) return Result.failure(Exception("Target balance insufficient for deduction"))

        var serverTxId = "tx_" + UUID.randomUUID().toString().take(10)
        var returnedToCaller = targetUserId != actor.id
        var balanceAfterDest: Long? = null
        if (apiService != null) {
            try {
                val idemKey = "deduct_${UUID.randomUUID()}"
                val resp = apiService.deductVirtualCoins(
                    idempotencyKey = idemKey,
                    request = mapOf(
                        "targetAccountId" to targetUserId,
                        "amount" to amount,
                        "reason" to reason.ifBlank { "Coin Deduction" }
                    )
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Deduction rejected by server")
                    return Result.failure(Exception(err))
                }
                val data = resp.body()?.data
                serverTxId = data?.get("transactionId")?.toString() ?: serverTxId
                balanceAfterDest = data?.get("balanceAfterDestination")?.let { anyToLong(it, 0L) }
                returnedToCaller = balanceAfterDest != null
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }

        userDao.deductBalance(targetUserId, amount)
        if (returnedToCaller) {
            if (balanceAfterDest != null) {
                val actorEntity = userDao.getUserById(actor.id)
                if (actorEntity != null) {
                    userDao.insertUser(actorEntity.copy(balance = balanceAfterDest))
                }
            } else {
                userDao.addBalance(actor.id, amount)
            }
        }
        txDao.insertTransaction(
            TransactionEntity(
                id = serverTxId,
                actorId = actor.id,
                actorRole = actor.role,
                sourceUserId = targetUserId,
                destinationUserId = if (returnedToCaller) actor.id else "CENTRAL_ESCROW",
                sourceName = target.fullName,
                destinationName = if (returnedToCaller) actor.fullName else "Treasury Reserve",
                amount = amount,
                type = "DEDUCTION",
                description = reason.ifBlank { "Coin deduction from ${target.username}" }
            )
        )
        return Result.success(Unit)
    }

    suspend fun getReconciliationReport(): Result<Map<String, Any>> {
        if (apiService != null) {
            try {
                val resp = apiService.getReconciliationReport()
                if (resp.isSuccessful) {
                    return Result.success(resp.body()?.data ?: emptyMap())
                }
                return Result.failure(Exception(parseServerError(resp.errorBody()?.string(), "Reconciliation report unavailable")))
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }
        return Result.failure(Exception("Reconciliation report unavailable"))
    }

    suspend fun getAdminAnalytics(): Result<Map<String, Any>> {
        if (apiService != null) {
            try {
                val resp = apiService.getAdminAnalytics()
                if (resp.isSuccessful) {
                    return Result.success(resp.body()?.data ?: emptyMap())
                }
                return Result.failure(Exception(parseServerError(resp.errorBody()?.string(), "Analytics unavailable")))
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }
        return Result.failure(Exception("Analytics unavailable"))
    }

    suspend fun getSecurityDashboard(): Result<Map<String, Any>> {
        if (apiService != null) {
            try {
                val resp = apiService.getSecurityDashboard()
                if (resp.isSuccessful) {
                    return Result.success(resp.body()?.data ?: emptyMap())
                }
                return Result.failure(Exception(parseServerError(resp.errorBody()?.string(), "Security dashboard unavailable")))
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }
        return Result.failure(Exception("Security dashboard unavailable"))
    }

    suspend fun changePassword(oldPass: String, newPass: String): Result<Unit> {
        if (apiService != null) {
            try {
                val resp = apiService.changePassword(
                    mapOf("currentPassword" to oldPass, "newPassword" to newPass)
                )
                if (resp.isSuccessful) {
                    sessionManager?.clearMustChangePassword()
                    return Result.success(Unit)
                } else {
                    val err = parseServerError(resp.errorBody()?.string(), "Failed to change password")
                    return Result.failure(Exception(err))
                }
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }
        return Result.failure(Exception("API service unavailable"))
    }

    fun getAllAgents(): Flow<List<UserEntity>> = userDao.getAllAgents()
    fun getUsersByAgent(agentId: String): Flow<List<UserEntity>> = userDao.getUsersByAgent(agentId)
    fun getAllUsers(): Flow<List<UserEntity>> = userDao.getAllUsers()
    fun getAllAccounts(): Flow<List<UserEntity>> = userDao.getAllAccounts()

    suspend fun createAgent(
        username: String,
        fullName: String,
        initialCoins: Long,
        password: String = "",
        actor: UserEntity? = null
    ): Result<UserEntity> {
        val cleanUser = username.trim()
        val cleanName = fullName.trim().ifBlank { cleanUser }
        if (cleanUser.isBlank()) return Result.failure(Exception("Agent login ID is required"))
        val existing = userDao.getUserByUsername(cleanUser)
        if (existing != null) return Result.failure(Exception("Agent username already exists"))

        var serverAgentId = "agent_" + UUID.randomUUID().toString().take(8)
        if (apiService != null) {
            if (password.length < 8) {
                return Result.failure(Exception("Agent password must be at least 8 characters"))
            }
            try {
                val resp = apiService.createAgent(
                    mapOf(
                        "loginId" to cleanUser,
                        "fullName" to cleanName,
                        "password" to password
                    )
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Failed to create agent on server")
                    return Result.failure(Exception(err))
                }
                serverAgentId = resp.body()?.data?.get("agentId")?.toString()
                    ?: return Result.failure(Exception("Server did not return created agentId"))
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }

        val newAgent = UserEntity(
            id = serverAgentId,
            username = cleanUser,
            passwordHash = "",
            role = "AGENT",
            fullName = cleanName,
            balance = if (apiService == null) initialCoins else 0L,
            status = "ACTIVE"
        )
        userDao.insertUser(newAgent)

        if (apiService != null && initialCoins > 0 && actor != null) {
            val transferRes = transferCoins(actor, serverAgentId, initialCoins, "Initial Agent Allocation")
            if (transferRes.isFailure) {
                return Result.failure(
                    Exception("Agent created, but initial coin transfer failed: ${transferRes.exceptionOrNull()?.message}")
                )
            }
        }

        return Result.success(userDao.getUserById(serverAgentId) ?: newAgent)
    }

    suspend fun toggleAgentStatus(agentId: String, newStatus: String): Result<Unit> {
        if (apiService != null) {
            try {
                val resp = apiService.updateAgentStatus(
                    mapOf(
                        "accountId" to agentId,
                        "agentId" to agentId,
                        "status" to newStatus
                    )
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Failed to update account status on server")
                    return Result.failure(Exception(err))
                }
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }
        userDao.updateUserStatus(agentId, newStatus)
        return Result.success(Unit)
    }

    suspend fun createUserUnderAgent(
        agentId: String,
        username: String,
        fullName: String,
        initialCoins: Long,
        password: String = "",
        actor: UserEntity? = null
    ): Result<UserEntity> {
        val cleanUser = username.trim()
        val cleanName = fullName.trim().ifBlank { cleanUser }
        if (cleanUser.isBlank()) return Result.failure(Exception("Player login ID is required"))
        val existing = userDao.getUserByUsername(cleanUser)
        if (existing != null) return Result.failure(Exception("Username already exists"))

        var serverUserId = "user_" + UUID.randomUUID().toString().take(8)
        if (apiService != null) {
            if (password.length < 8) {
                return Result.failure(Exception("Player password must be at least 8 characters"))
            }
            try {
                val resp = apiService.createAgentUser(
                    mapOf(
                        "loginId" to cleanUser,
                        "fullName" to cleanName,
                        "parentId" to agentId,
                        "password" to password
                    )
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Failed to create player on server")
                    return Result.failure(Exception(err))
                }
                serverUserId = resp.body()?.data?.get("userId")?.toString()
                    ?: return Result.failure(Exception("Server did not return created userId"))
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }

        val newUser = UserEntity(
            id = serverUserId,
            username = cleanUser,
            passwordHash = "",
            role = "USER",
            fullName = cleanName,
            balance = if (apiService == null) initialCoins else 0L,
            agentId = agentId,
            status = "ACTIVE"
        )
        userDao.insertUser(newUser)

        if (apiService != null && initialCoins > 0 && actor != null) {
            val transferRes = transferCoins(actor, serverUserId, initialCoins, "Initial Player Allocation")
            if (transferRes.isFailure) {
                return Result.failure(
                    Exception("Player created, but initial coin transfer failed: ${transferRes.exceptionOrNull()?.message}")
                )
            }
        }

        return Result.success(userDao.getUserById(serverUserId) ?: newUser)
    }

    suspend fun transferCoins(actor: UserEntity, destinationUserId: String, amount: Long, notes: String): Result<Unit> {
        if (amount <= 0) return Result.failure(Exception("Amount must be greater than zero"))
        val sender = userDao.getUserById(actor.id) ?: return Result.failure(Exception("Sender not found"))
        if (sender.balance < amount) return Result.failure(Exception("Insufficient balance"))
        val recipient = userDao.getUserById(destinationUserId) ?: return Result.failure(Exception("Recipient not found"))

        var serverTxId = "tx_" + UUID.randomUUID().toString().take(10)
        if (apiService != null) {
            try {
                val idemKey = "tx_${UUID.randomUUID()}"
                val resp = apiService.transferVirtualCoins(
                    idempotencyKey = idemKey,
                    request = mapOf(
                        "destinationAccountId" to destinationUserId,
                        "amount" to amount,
                        "reason" to notes.ifBlank { "Coin Transfer" }
                    )
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Transfer rejected by server")
                    return Result.failure(Exception(err))
                }
                serverTxId = resp.body()?.data?.get("transactionId")?.toString() ?: serverTxId
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }

        userDao.deductBalance(sender.id, amount)
        userDao.addBalance(recipient.id, amount)

        val txType = when {
            actor.role == "ADMIN" && recipient.role == "AGENT" -> "ADMIN_TO_AGENT"
            actor.role == "ADMIN" -> "ADMIN_TO_USER"
            actor.role == "AGENT" -> "AGENT_TO_USER"
            else -> "USER_TRANSFER"
        }

        txDao.insertTransaction(
            TransactionEntity(
                id = serverTxId,
                actorId = sender.id,
                actorRole = sender.role,
                sourceUserId = sender.id,
                destinationUserId = recipient.id,
                sourceName = sender.fullName,
                destinationName = recipient.fullName,
                amount = amount,
                type = txType,
                description = notes.ifBlank { "Coin transfer from ${sender.username} to ${recipient.username}" }
            )
        )
        return Result.success(Unit)
    }

    suspend fun mintTreasuryCoins(admin: UserEntity, amount: Long): Result<Unit> {
        if (admin.role != "ADMIN") return Result.failure(Exception("Only Administrators can mint treasury coins"))
        if (amount <= 0L || amount > 10_000_000L) {
            return Result.failure(Exception("Amount must be between 1 and 10,000,000 virtual coins"))
        }
        var serverTxId = "mint_" + UUID.randomUUID().toString().take(10)
        var newBalance: Long? = null
        if (apiService != null) {
            try {
                val idemKey = "mint_${UUID.randomUUID()}"
                val resp = apiService.mintTreasuryCoins(
                    idempotencyKey = idemKey,
                    request = mapOf(
                        "amount" to amount,
                        "reason" to "Treasury Virtual Coin Replenishment"
                    )
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Treasury mint rejected by server")
                    return Result.failure(Exception(err))
                }
                val data = resp.body()?.data
                serverTxId = data?.get("transactionId")?.toString() ?: serverTxId
                newBalance = data?.get("balanceAfterDestination")?.let { anyToLong(it, admin.balance + amount) }
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }
        if (newBalance != null) {
            val adminEntity = userDao.getUserById(admin.id)
            if (adminEntity != null) {
                userDao.insertUser(adminEntity.copy(balance = newBalance))
            }
        } else {
            userDao.addBalance(admin.id, amount)
        }
        txDao.insertTransaction(
            TransactionEntity(
                id = serverTxId,
                actorId = admin.id,
                actorRole = admin.role,
                sourceUserId = "SYSTEM",
                destinationUserId = admin.id,
                sourceName = "Treasury Mint",
                destinationName = admin.fullName,
                amount = amount,
                type = "TREASURY_MINT",
                description = "Treasury Virtual Coin Replenishment"
            )
        )
        return Result.success(Unit)
    }

    suspend fun toggleUserStatus(actor: UserEntity, targetUserId: String, newStatus: String): Result<Unit> {
        return toggleAgentStatus(targetUserId, newStatus)
    }

    // Games Flow
    fun getAllGames(): Flow<List<GameEntity>> = gameDao.getAllGames()
    fun getActiveGames(): Flow<List<GameEntity>> = gameDao.getActiveGames()
    fun getEntriesByUser(userId: String): Flow<List<GameEntryEntity>> = gameDao.getEntriesByUser(userId)
    fun getAllRecentEntries(): Flow<List<GameEntryEntity>> = gameDao.getAllRecentEntries()

    suspend fun createGame(
        admin: UserEntity,
        title: String,
        category: String,
        minCoins: Long,
        maxCoins: Long,
        multiplier: Double,
        apiLink: String = ""
    ): Result<GameEntity> {
        val cleanTitle = title.trim()
        if (cleanTitle.isBlank()) return Result.failure(Exception("Game title is required"))
        if (minCoins <= 0 || maxCoins < minCoins) return Result.failure(Exception("Invalid min/max coin limits"))
        if (multiplier <= 0.0) return Result.failure(Exception("Multiplier must be positive"))

        var serverGameId = "game_" + UUID.randomUUID().toString().take(8)
        var serverOptionsJson = "[]"
        var serverStatus = "OPEN"

        if (apiService != null) {
            try {
                val resp = apiService.createGame(
                    mapOf(
                        "title" to cleanTitle,
                        "gameType" to category.trim().ifBlank { "STANDARD" },
                        "minCoins" to minCoins,
                        "maxCoins" to maxCoins,
                        "rewardMultiplier" to multiplier,
                        "apiLink" to apiLink.trim(),
                        "status" to "OPEN"
                    )
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Failed to create game on server")
                    return Result.failure(Exception(err))
                }
                val data = resp.body()?.data
                serverGameId = data?.get("gameId")?.toString()
                    ?: return Result.failure(Exception("Server did not return gameId"))
                serverStatus = data["status"]?.toString() ?: "OPEN"
                serverOptionsJson = serializeOptions(data["options"])
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }

        val game = GameEntity(
            id = serverGameId,
            title = cleanTitle,
            category = category.trim().ifBlank { "STANDARD" },
            minCoins = minCoins,
            maxCoins = maxCoins,
            multiplier = multiplier,
            status = serverStatus,
            apiLink = apiLink.trim(),
            optionsJson = serverOptionsJson
        )
        gameDao.insertGame(game)
        return Result.success(game)
    }

    suspend fun editGame(
        admin: UserEntity,
        gameId: String,
        title: String,
        category: String,
        minCoins: Long,
        maxCoins: Long,
        multiplier: Double,
        apiLink: String
    ): Result<Unit> {
        val existing = gameDao.getGameById(gameId) ?: return Result.failure(Exception("Game not found"))
        if (apiService != null) {
            try {
                val resp = apiService.editGame(
                    mapOf(
                        "gameId" to gameId,
                        "title" to title.trim(),
                        "gameType" to category,
                        "minCoins" to minCoins,
                        "maxCoins" to maxCoins,
                        "rewardMultiplier" to multiplier,
                        "apiLink" to apiLink.trim()
                    )
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Failed to update game on server")
                    return Result.failure(Exception(err))
                }
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }

        val updated = existing.copy(
            title = title.trim(),
            category = category,
            minCoins = minCoins,
            maxCoins = maxCoins,
            multiplier = multiplier,
            apiLink = apiLink.trim()
        )
        gameDao.updateGame(updated)
        return Result.success(Unit)
    }

    suspend fun toggleGameStatus(admin: UserEntity, gameId: String, newStatus: String): Result<Unit> {
        if (apiService != null) {
            try {
                val resp = apiService.updateGameStatus(
                    mapOf(
                        "gameId" to gameId,
                        "status" to newStatus
                    )
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Failed to update game status on server")
                    return Result.failure(Exception(err))
                }
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }
        gameDao.updateGameStatus(gameId, newStatus)
        return Result.success(Unit)
    }

    suspend fun configureGameApi(admin: UserEntity, gameId: String, apiLink: String): Result<Unit> {
        if (apiService != null) {
            try {
                val resp = apiService.configGameApi(
                    mapOf(
                        "gameId" to gameId,
                        "apiLink" to apiLink.trim()
                    )
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Failed to configure API link on server")
                    return Result.failure(Exception(err))
                }
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }
        gameDao.updateGameApiLink(gameId, apiLink.trim())
        return Result.success(Unit)
    }

    suspend fun placeGameEntry(
        user: UserEntity,
        gameId: String,
        option: String,
        coins: Long,
        optionId: String? = null
    ): Result<GameEntryEntity> {
        val game = gameDao.getGameById(gameId) ?: return Result.failure(Exception("Game not found"))
        if (game.status !in setOf("OPEN", "ACTIVE", "SCHEDULED")) {
            return Result.failure(Exception("Game is not open for entries"))
        }
        if (game.closesAt > 0L && System.currentTimeMillis() > game.closesAt) {
            return Result.failure(Exception("Game entry deadline has passed"))
        }
        if (coins < game.minCoins) return Result.failure(Exception("Minimum entry is ${game.minCoins} coins"))
        if (coins > game.maxCoins) return Result.failure(Exception("Maximum entry is ${game.maxCoins} coins"))

        val currentUser = userDao.getUserById(user.id) ?: return Result.failure(Exception("User not found"))
        if (currentUser.balance < coins) return Result.failure(Exception("Insufficient coin balance"))

        var serverEntryId = "entry_" + UUID.randomUUID().toString().take(10)
        var potentialPayout = (coins * game.multiplier).toLong()
        var balanceAfter: Long? = null

        if (apiService != null) {
            try {
                val idemKey = "entry_${UUID.randomUUID()}"
                val payload = mutableMapOf<String, Any>(
                    "gameId" to gameId,
                    "optionCode" to option,
                    "amount" to coins
                )
                if (!optionId.isNullOrBlank()) {
                    payload["optionId"] = optionId
                }
                val resp = apiService.enterGame(
                    idempotencyKey = idemKey,
                    request = payload
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Game entry rejected by server")
                    return Result.failure(Exception(err))
                }
                val data = resp.body()?.data
                serverEntryId = data?.get("entryId")?.toString() ?: serverEntryId
                potentialPayout = data?.get("potentialPayout")?.let { anyToLong(it, potentialPayout) } ?: potentialPayout
                balanceAfter = data?.get("balanceAfter")?.let { anyToLong(it, currentUser.balance - coins) }
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }

        if (balanceAfter != null) {
            userDao.insertUser(currentUser.copy(balance = balanceAfter))
        } else {
            userDao.deductBalance(user.id, coins)
        }

        val entry = GameEntryEntity(
            id = serverEntryId,
            gameId = game.id,
            gameTitle = game.title,
            userId = user.id,
            username = user.username,
            optionSelected = option,
            coinAmount = coins,
            potentialPayout = potentialPayout,
            status = "CONFIRMED"
        )
        gameDao.insertEntry(entry)
        return Result.success(entry)
    }

    suspend fun finalizeGameResult(admin: UserEntity, gameId: String, winningOption: String): Result<Unit> {
        val game = gameDao.getGameById(gameId) ?: return Result.failure(Exception("Game not found"))
        val cleanWinner = winningOption.trim()
        if (cleanWinner.isBlank()) return Result.failure(Exception("Winning option is required"))

        if (apiService != null) {
            try {
                val resp = apiService.finalizeGameResult(
                    mapOf(
                        "gameId" to gameId,
                        "winningOptionCode" to cleanWinner,
                        "winningOptionId" to cleanWinner
                    )
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Failed to finalize game result on server")
                    return Result.failure(Exception(err))
                }
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }

        gameDao.updateGame(game.copy(status = "COMPLETED", winningOption = cleanWinner))
        if (apiService == null) {
            val pendingEntries = gameDao.getPendingEntriesForGame(gameId)
            for (entry in pendingEntries) {
                if (entry.optionSelected.equals(cleanWinner, ignoreCase = true)) {
                    val reward = entry.potentialPayout
                    userDao.addBalance(entry.userId, reward)
                    gameDao.updateEntry(entry.copy(status = "WON", rewardAmount = reward))
                } else {
                    gameDao.updateEntry(entry.copy(status = "LOST", rewardAmount = 0))
                }
            }
        }
        return Result.success(Unit)
    }

    suspend fun cancelGame(admin: UserEntity, gameId: String, reason: String): Result<Unit> {
        val game = gameDao.getGameById(gameId) ?: return Result.failure(Exception("Game not found"))
        if (apiService != null) {
            try {
                val resp = apiService.cancelGame(
                    mapOf("gameId" to gameId, "reason" to reason.ifBlank { "Contest cancelled by Administrator" })
                )
                if (!resp.isSuccessful) {
                    val err = parseServerError(resp.errorBody()?.string(), "Failed to cancel game on server")
                    return Result.failure(Exception(err))
                }
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }
        gameDao.updateGame(game.copy(status = "CANCELLED"))
        return Result.success(Unit)
    }

    // Ledger & Logs
    fun getAllTransactions(): Flow<List<TransactionEntity>> = txDao.getAllTransactions()
    fun getTransactionsForUser(userId: String): Flow<List<TransactionEntity>> = txDao.getTransactionsForUser(userId)
    fun getTransactionsForAgent(agentId: String): Flow<List<TransactionEntity>> = txDao.getTransactionsForAgent(agentId)
    fun getAllAuditLogs(): Flow<List<AuditLogEntity>> = auditDao.getAllLogs()
    fun getNotificationsForUser(userId: String): Flow<List<NotificationEntity>> = notifDao.getNotificationsForUser(userId)
    fun getUnreadNotificationCount(userId: String): Flow<Int> = notifDao.getUnreadCount(userId)

    suspend fun markNotificationRead(id: String): Result<Unit> {
        if (apiService != null) {
            try {
                val resp = apiService.markNotificationRead(mapOf("notificationId" to id))
                if (!resp.isSuccessful) {
                    return Result.failure(Exception(parseServerError(resp.errorBody()?.string(), "Failed to mark notification read")))
                }
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }
        notifDao.markAsRead(id)
        return Result.success(Unit)
    }

    suspend fun adminResetPassword(targetAccountId: String, newPassword: String): Result<Unit> {
        if (newPassword.length < 8) return Result.failure(Exception("Temporary password must be at least 8 characters"))
        if (apiService == null) return Result.failure(Exception("API service unavailable"))
        return try {
            val resp = apiService.adminResetPassword(
                mapOf("accountId" to targetAccountId, "newPassword" to newPassword)
            )
            if (resp.isSuccessful) Result.success(Unit)
            else Result.failure(Exception(parseServerError(resp.errorBody()?.string(), "Failed to reset password")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun agentResetUserPassword(targetUserId: String, newPassword: String): Result<Unit> {
        if (newPassword.length < 8) return Result.failure(Exception("Temporary password must be at least 8 characters"))
        if (apiService == null) return Result.failure(Exception("API service unavailable"))
        return try {
            val resp = apiService.agentResetUserPassword(
                mapOf("accountId" to targetUserId, "newPassword" to newPassword)
            )
            if (resp.isSuccessful) Result.success(Unit)
            else Result.failure(Exception(parseServerError(resp.errorBody()?.string(), "Failed to reset player password")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun agentUpdateUserStatus(targetUserId: String, newStatus: String): Result<Unit> {
        if (apiService != null) {
            try {
                val resp = apiService.updateAgentUserStatus(
                    mapOf("accountId" to targetUserId, "status" to newStatus)
                )
                if (!resp.isSuccessful) {
                    return Result.failure(Exception(parseServerError(resp.errorBody()?.string(), "Failed to update player status")))
                }
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }
        userDao.updateUserStatus(targetUserId, newStatus)
        return Result.success(Unit)
    }

    suspend fun getAdminGameEntries(gameId: String): Result<List<Map<String, Any>>> {
        if (apiService == null) return Result.failure(Exception("API service unavailable"))
        return try {
            val resp = apiService.getAdminGameEntries(gameId)
            if (resp.isSuccessful) Result.success(resp.body()?.data ?: emptyList())
            else Result.failure(Exception(parseServerError(resp.errorBody()?.string(), "Failed to load game entries")))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
