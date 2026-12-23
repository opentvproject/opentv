package app.opentv.core

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AwakeCountTest {
    @Test
    fun `the screen stays held until the last holder lets go, whatever the order`() {
        val count = AwakeCount()
        assertThat(count.acquire()).isTrue()   // the guide's preview
        assertThat(count.acquire()).isFalse()  // the player arrives while the guide is still leaving
        assertThat(count.release()).isFalse()  // the guide goes: the player still holds it (#136)
        assertThat(count.held).isTrue()
        assertThat(count.release()).isTrue()   // the player goes
        assertThat(count.held).isFalse()
    }

    @Test
    fun `letting go more often than taking does not go below nothing`() {
        val count = AwakeCount()
        assertThat(count.release()).isFalse()
        assertThat(count.acquire()).isTrue()
        assertThat(count.held).isTrue()
        assertThat(count.release()).isTrue()
        assertThat(count.release()).isFalse()
        assertThat(count.acquire()).isTrue()
    }
}
