package org.booklore.service.search.text;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ArabicSearchNormalizerTest {

    @Test
    void preservesMinimalPairMaktabahVsMaktabuhuInStandardTierWhileFoldingInLooseTier() {
        String library = "مَكْتَبَة";   // maktabah ("library" with tashkeel & teh marbuta)
        String hisOffice = "مَكْتَبُهُ"; // maktabuhu ("his office" with tashkeel & heh)

        // Tier 2 (Standard): strips tashkeel, but MUST keep ة != ه so exact 'مكتبة' outranks 'مكتبه'
        assertThat(ArabicSearchNormalizer.normalizeStandard(library)).isEqualTo("مكتبة");
        assertThat(ArabicSearchNormalizer.normalizeStandard(hisOffice)).isEqualTo("مكتبه");
        assertThat(ArabicSearchNormalizer.normalizeStandard(library))
                .isNotEqualTo(ArabicSearchNormalizer.normalizeStandard(hisOffice));

        // Tier 3 (Loose): folds ة -> ه so casual keyboard typing 'مكتبه' still recalls 'مكتبة'
        assertThat(ArabicSearchNormalizer.normalizeLoose(library))
                .isEqualTo(ArabicSearchNormalizer.normalizeLoose(hisOffice))
                .isEqualTo("مكتبه");
    }

    @Test
    void decomposesPdfArabicPresentationFormsAndLigaturesWithoutLosingDisplayVocalization() {
        // U+FEFB = ﻻ (Lam-Alef ligature), U+FDF2 = ﷲ (Allah ligature), U+FB01 = ﬁ (fi ligature)
        String pdfExtracted = "\uFEFB \u0625\u0650\u0644\u064E\u0670\u0647\u064E \u0625\u0650\u0644\u0651\u064E\u0627 \uFDF2 — \uFB01rst edition";

        String display = ArabicSearchNormalizer.normalizeDisplay(pdfExtracted);
        assertThat(display).contains("لا");
        assertThat(display).contains("first edition");
        // Display tier preserves vocalization (kasra/shadda)
        assertThat(display).contains("\u0650");

        String standard = ArabicSearchNormalizer.normalizeStandard(pdfExtracted);
        assertThat(standard).contains("لا اله الا");
        assertThat(standard).contains("first edition");
    }

    @Test
    void stripsTatweelHarakatAndUnifiesAlefVariantsAndIndicDigits() {
        String vocalized = "مُـقَـدِّمَـةُ ابْنِ خَلْدُون — طَبْعَة ١٤٤٥هـ / ۱۴۴۵";

        assertThat(ArabicSearchNormalizer.normalizeStandard(vocalized))
                .isEqualTo("مقدمة ابن خلدون — طبعة 1445ه / 1445");

        assertThat(ArabicSearchNormalizer.normalizeStandard("أحمد إبراهيم آداب ٱلعلوم"))
                .isEqualTo("احمد ابراهيم اداب العلوم");
    }

    @Test
    void preservesAlefMaqsuraInStandardAndFoldsInLooseAlongsidePersianKeyboardVariants() {
        String musa = "موسى على الهدى";
        String persianKeyboard = "موسی علی کتاب";

        assertThat(ArabicSearchNormalizer.normalizeStandard(musa)).isEqualTo("موسى على الهدى");
        assertThat(ArabicSearchNormalizer.normalizeLoose(musa)).isEqualTo("موسي علي الهدي");
        assertThat(ArabicSearchNormalizer.normalizeLoose(persianKeyboard)).isEqualTo("موسي علي كتاب");
    }

    @Test
    void foldsLatinDiacriticsAndSpecialLigatures() {
        String authors = "Søren Kierkegaard, Stanisław Lem & Fyodor Dostoyevský — Straße";
        assertThat(ArabicSearchNormalizer.normalizeStandard(authors))
                .isEqualTo("soren kierkegaard, stanislaw lem & fyodor dostoyevsky — strasse");
    }
}
