package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.backend.model.UserProfileDto
import com.example.core.network.AuthState
import com.example.core.network.SessionManager
import com.example.core.security.SecureTokenStorage
import com.example.data.local.entity.GameEntity
import com.example.ui.screens.parseGameOptions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EndToEndContractTest {

    private lateinit var context: Context
    private lateinit var tokenStorage: SecureTokenStorage
    private lateinit var sessionManager: SessionManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tokenStorage = SecureTokenStorage(context)
        tokenStorage.clearSession()
        sessionManager = SessionManager(tokenStorage)
    }

    @After
    fun tearDown() {
        tokenStorage.clearSession()
    }

    @Test
    fun testClearMustChangePasswordTransitionsToAuthenticated() {
        val user = UserProfileDto(
            id = "u_admin_1",
            loginId = "admin",
            role = "ADMIN",
            status = "ACTIVE",
            fullName = "Chief Admin",
            mustChangePassword = true
        )
        sessionManager.setAuthenticated(user, "mhk_acc_test", "mhk_ref_test")
        assertTrue(sessionManager.authState.value is AuthState.PasswordChangeRequired)

        sessionManager.clearMustChangePassword()
        val state = sessionManager.authState.value
        assertTrue(state is AuthState.Authenticated)
        assertEquals(false, (state as AuthState.Authenticated).user.mustChangePassword)
    }

    @Test
    fun testParseGameOptionsUsesServerOptionsJson() {
        val game = GameEntity(
            id = "g1",
            title = "Color Wheel",
            category = "COLOR_WHEEL",
            minCoins = 100,
            maxCoins = 5000,
            multiplier = 3.0,
            status = "OPEN",
            optionsJson = """[{"option_id":"opt-r","option_code":"RED","display_name":"Crimson Red"},{"option_id":"opt-b","option_code":"BLUE","display_name":"Royal Blue"}]"""
        )
        val parsed = parseGameOptions(game)
        assertEquals(2, parsed.size)
        assertEquals("opt-r", parsed[0].optionId)
        assertEquals("RED", parsed[0].optionCode)
        assertEquals("Crimson Red", parsed[0].displayName)
        assertEquals("opt-b", parsed[1].optionId)
    }

    @Test
    fun testParseGameOptionsFallsBackToCategoryDefaults() {
        val game = GameEntity(
            id = "g2",
            title = "Lucky Dice",
            category = "LUCKY_DICE",
            minCoins = 10,
            maxCoins = 1000,
            multiplier = 5.0,
            status = "OPEN",
            optionsJson = "[]"
        )
        val parsed = parseGameOptions(game)
        assertEquals(6, parsed.size)
        assertNull(parsed[0].optionId)
        assertEquals("1", parsed[0].optionCode)
        assertEquals("6", parsed[5].optionCode)
    }
}
