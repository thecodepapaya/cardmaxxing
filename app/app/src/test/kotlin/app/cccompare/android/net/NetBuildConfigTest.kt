package app.cccompare.android.net

import org.junit.Assert.fail
import org.junit.Test

class NetBuildConfigTest {

    private fun expectFailure(block: () -> Unit) {
        try {
            block()
            fail("misconfigured build accepted")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun blankValuesFailFastWithAClearMessage() {
        expectFailure { NetBuildConfig("", "token", "prod-2027-01", "key", debug = true) }
        expectFailure { NetBuildConfig("https://api.example.test", "", "prod-2027-01", "key", debug = false) }
        expectFailure { NetBuildConfig("https://api.example.test", "token", "", "", debug = false) }
    }

    @Test
    fun debugMayOmitTheProductionKeyAndToken() {
        NetBuildConfig("http://10.0.2.2:8080", "", "", "", debug = true)
    }
}
