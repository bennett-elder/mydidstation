package com.willingtocode.mydidstation

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The "names only" privacy toggle, and the resolver it drives.
 *
 * When names only is on, a number with a local name or a provider description shows that
 * name and nothing else; the number appears only when nothing names it. When it is off, the
 * plain number is shown, which is what the app showed before names existed. The resolver is
 * the same hook Contacts will feed names into later.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NamesOnlyTest {

    private class FakeBox : SecretBox {
        override fun seal(purpose: String, plain: String): String = "$purpose|$plain"

        override fun open(purpose: String, sealed: String): Unsealed =
            if (sealed.substringBefore('|') == purpose) {
                Unsealed.Ok(sealed.substringAfter('|'))
            } else {
                Unsealed.Unreadable
            }
    }

    private lateinit var voice: Voice

    @Before
    fun setUp() {
        val settings = VoiceSettings(RuntimeEnvironment.getApplication(), FakeBox())
        voice = Voice(RuntimeEnvironment.getApplication(), settings)
    }

    @Test
    fun `names only is on by default`() {
        assertEquals(true, voice.namesOnly.value)
    }

    @Test
    fun `a number with a local name shows only the name`() {
        voice.setDidLocalName("5551234567", "Kitchen")
        assertEquals("Kitchen", voice.labelForNumber("5551234567"))
    }

    @Test
    fun `a number with a description shows the description`() {
        assertEquals(
            "Home line",
            voice.labelForNumber("5551234567", "Home line"),
        )
    }

    @Test
    fun `the editable note beats the city description`() {
        assertEquals(
            "Home phone",
            voice.labelForNumber("5551234567", "MIAMI, FL", "Home phone"),
        )
    }

    @Test
    fun `the local name beats the note and the description`() {
        voice.setDidLocalName("5551234567", "Kitchen")
        assertEquals(
            "Kitchen",
            voice.labelForNumber("5551234567", "MIAMI, FL", "Home phone"),
        )
    }

    @Test
    fun `a number with only a note still shows the note`() {
        assertEquals(
            "Nana's calls",
            voice.labelForNumber("5559876543", "", "Nana's calls"),
        )
    }

    @Test
    fun `a number with no name falls back to the pretty number`() {
        assertEquals("(555) 123-4567", voice.labelForNumber("5551234567"))
    }

    @Test
    fun `a number-only label resolves the account name from the pulled-down DID list`() {
        // Seed the DID cache the way an updated app would (the old version wrote it, the new
        // version restores it), with the account-level description/note already present.
        val cache = "[{\"did\":\"5551234567\",\"description\":\"MIAMI, FL\",\"note\":\"Home phone\",\"routing\":\"account:100001_VoIP\",\"voicemail\":\"\",\"dialtime\":0,\"pop\":\"16\"}]"
        val settings = VoiceSettings(RuntimeEnvironment.getApplication(), FakeBox())
        settings.didCache = cache
        val restored = Voice(RuntimeEnvironment.getApplication(), settings)
        // The label is given only the number, as the Texts list and call history do, and it
        // still resolves the account's own name without any local edit.
        assertEquals("Home phone", restored.labelForNumber("5551234567"))
    }

    @Test
    fun `names only off shows the number and the name`() {
        voice.setDidLocalName("5551234567", "Kitchen")
        voice.setNamesOnly(false)
        assertEquals("(555) 123-4567 · Kitchen", voice.labelForNumber("5551234567", "Home line"))
    }

    @Test
    fun `names only off shows the number and the description when there is no local name`() {
        voice.setNamesOnly(false)
        assertEquals("(555) 123-4567 · Home line", voice.labelForNumber("5551234567", "Home line"))
    }
}
