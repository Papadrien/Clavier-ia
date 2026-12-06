package fr.junade.taipo.suggestion

import android.text.InputType
import fr.junade.taipo.clipboard.NumericPaste
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SuggestionPolicyTest {

    private val text = InputType.TYPE_CLASS_TEXT

    @Test
    fun `texte libre, multiligne et a majuscule automatique sont autorises`() {
        assertTrue(SuggestionPolicy.allowsSuggestions(text))
        assertTrue(SuggestionPolicy.allowsSuggestions(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        assertTrue(SuggestionPolicy.allowsSuggestions(text or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
        assertTrue(SuggestionPolicy.allowsSuggestions(text or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE))
        assertTrue(SuggestionPolicy.allowsSuggestions(text or InputType.TYPE_TEXT_VARIATION_NORMAL))
    }

    @Test
    fun `mots de passe, e-mail et filtre sont exclus`() {
        listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_FILTER,
        ).forEach { variation ->
            assertFalse(SuggestionPolicy.allowsSuggestions(text or variation), "variation $variation")
        }
    }

    @Test
    fun `une adresse web recoit des mots, mais ni apprentissage ni emoji`() {
        val uri = text or InputType.TYPE_TEXT_VARIATION_URI
        assertTrue(SuggestionPolicy.allowsSuggestions(uri))
        assertTrue(SuggestionPolicy.allowsSuggestions(uri or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        assertFalse(SuggestionPolicy.allowsLearning(uri))
        assertFalse(SuggestionPolicy.allowsEmojiSuggestions(uri))
    }

    @Test
    fun `le texte libre garde l apprentissage et les emoji, les mots de passe aucun`() {
        assertTrue(SuggestionPolicy.allowsLearning(text))
        assertTrue(SuggestionPolicy.allowsEmojiSuggestions(text))
        assertFalse(SuggestionPolicy.allowsLearning(text or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertFalse(SuggestionPolicy.allowsEmojiSuggestions(text or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertFalse(SuggestionPolicy.allowsLearning(InputType.TYPE_CLASS_NUMBER))
    }

    @Test
    fun `l indicateur NO_SUGGESTIONS de l application est ignore`() {
        assertTrue(SuggestionPolicy.allowsSuggestions(text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        assertTrue(
            SuggestionPolicy.allowsSuggestions(
                text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            ),
        )
        // Les champs sensibles restent exclus, même avec l'indicateur.
        assertFalse(
            SuggestionPolicy.allowsSuggestions(
                text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            ),
        )
    }

    @Test
    fun `NO_SUGGESTIONS sur une ligne coupe l'apprentissage, pas les suggestions`() {
        val oneLine = text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        assertTrue(SuggestionPolicy.allowsSuggestions(oneLine))
        assertFalse(SuggestionPolicy.allowsLearning(oneLine))
        // Note multiligne (Google Keep) : l'apprentissage reste actif.
        assertTrue(SuggestionPolicy.allowsLearning(oneLine or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        // Les adresses e-mail restent proposées (identifiant de connexion).
        assertTrue(SuggestionPolicy.allowsEmailSuggestions(oneLine))
    }

    @Test
    fun `champs non textuels et absence de type sont exclus`() {
        assertFalse(SuggestionPolicy.allowsSuggestions(InputType.TYPE_CLASS_NUMBER))
        assertFalse(SuggestionPolicy.allowsSuggestions(InputType.TYPE_CLASS_PHONE))
        assertFalse(SuggestionPolicy.allowsSuggestions(InputType.TYPE_CLASS_DATETIME))
        assertFalse(SuggestionPolicy.allowsSuggestions(InputType.TYPE_NULL))
    }

    @Test
    fun `la puce de collage est proposee dans tout champ de texte, mots de passe compris`() {
        listOf(
            text,
            text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            text or InputType.TYPE_TEXT_VARIATION_URI,
            text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            text or InputType.TYPE_TEXT_VARIATION_FILTER,
        ).forEach { assertTrue(SuggestionPolicy.allowsPasteSuggestion(it), "inputType $it") }
        listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        ).forEach { assertTrue(SuggestionPolicy.allowsPasteSuggestion(text or it), "variation $it") }
        // Champs numériques (29/11/2026) : oui, la copie y est filtrée (numericPasteField) ; code PIN : oui, sans filtre.
        assertTrue(SuggestionPolicy.allowsPasteSuggestion(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertTrue(SuggestionPolicy.allowsPasteSuggestion(InputType.TYPE_CLASS_NUMBER))
        assertTrue(SuggestionPolicy.allowsPasteSuggestion(InputType.TYPE_CLASS_PHONE))
        assertTrue(SuggestionPolicy.allowsPasteSuggestion(InputType.TYPE_CLASS_DATETIME))
        assertFalse(SuggestionPolicy.allowsPasteSuggestion(0))
    }

    @Test
    fun `la copie est filtree dans les champs numeriques sauf le code PIN`() {
        assertEquals(NumericPaste.Field.NUMBER, SuggestionPolicy.numericPasteField(InputType.TYPE_CLASS_NUMBER))
        assertEquals(NumericPaste.Field.PHONE, SuggestionPolicy.numericPasteField(InputType.TYPE_CLASS_PHONE))
        assertEquals(NumericPaste.Field.DATETIME, SuggestionPolicy.numericPasteField(InputType.TYPE_CLASS_DATETIME))
        assertNull(SuggestionPolicy.numericPasteField(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertNull(SuggestionPolicy.numericPasteField(InputType.TYPE_CLASS_TEXT))
    }

    @Test
    fun `les adresses e-mail sont proposees en texte libre et dans les champs d'adresse`() {
        assertTrue(SuggestionPolicy.allowsEmailSuggestions(text))
        assertTrue(SuggestionPolicy.allowsEmailSuggestions(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        assertTrue(SuggestionPolicy.allowsEmailSuggestions(text or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE))
        assertTrue(SuggestionPolicy.allowsEmailSuggestions(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertTrue(SuggestionPolicy.allowsEmailSuggestions(text or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS))
    }

    @Test
    fun `les adresses e-mail ne sont ni apprises ni proposees dans les mots de passe, les URL, les filtres et les champs non texte`() {
        listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_FILTER,
        ).forEach { variation ->
            assertFalse(SuggestionPolicy.allowsEmailSuggestions(text or variation), "variation $variation")
        }
        assertFalse(SuggestionPolicy.allowsEmailSuggestions(InputType.TYPE_CLASS_NUMBER))
        assertFalse(SuggestionPolicy.allowsEmailSuggestions(InputType.TYPE_CLASS_PHONE))
        assertFalse(SuggestionPolicy.allowsEmailSuggestions(InputType.TYPE_NULL))
    }
}
