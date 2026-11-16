package io.sift.analysis;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class PorterStemmerTest {

    private final PorterStemmer stemmer = new PorterStemmer();

    @ParameterizedTest(name = "stem(\"{0}\") -> \"{1}\"")
    @CsvSource({
        // Step 1a
        "caresses, caress",
        "ponies, poni",
        "ties, ti",
        "caress, caress",
        "cats, cat",

        // Step 1b
        "feed, feed",
        "agreed, agre",
        "plastered, plaster",
        "bled, bled",
        "motoring, motor",
        "sing, sing",
        "conflated, conflat",
        "troubled, troubl",
        "sized, size",
        "hopping, hop",
        "tanned, tan",
        "falling, fall",
        "hissing, hiss",
        "fizzing, fizz",
        "failing, fail",
        "filing, file",

        // Step 1c
        "happy, happi",
        "sky, sky",

        // Step 2
        "relational, relat",
        "conditional, condit",
        "rational, ration",
        "valency, valenc",
        "hesitancy, hesit",
        "digitizer, digit",
        "conformabli, conform",
        "radicalli, radic",
        "differentli, differ",
        "vileli, vile",
        "analogousli, analog",
        "vietnamization, vietnam",
        "predication, predic",
        "operator, oper",
        "feudalism, feudal",
        "decisiveness, decis",
        "hopefulness, hope",
        "callousness, callous",
        "formaliti, formal",
        "sensitiviti, sensit",
        "sensibiliti, sensibl",

        // Step 3
        "triplicate, triplic",
        "formative, form",
        "formalize, formal",
        "electriciti, electr",
        "electrical, electr",
        "hopeful, hope",
        "goodness, good",

        // Step 4
        "revival, reviv",
        "allowance, allow",
        "inference, infer",
        "airliner, airlin",
        "gyroscopic, gyroscop",
        "adjustable, adjust",
        "defensible, defens",
        "irritant, irrit",
        "replacement, replac",
        "adjustment, adjust",
        "dependent, depend",
        "adoption, adopt",
        "homologou, homolog",
        "communism, commun",
        "activate, activ",
        "angulariti, angular",
        "effective, effect",
        "bowdlerize, bowdler",

        // Step 5
        "probate, probat",
        "rate, rate",
        "cease, ceas",
        "controlling, control",
        "roll, roll"
    })
    void testStandardPorterVocabulary(String input, String expected) {
        assertThat(stemmer.stem(input)).isEqualTo(expected);
    }

    @Test
    @DisplayName("Handles null and short words safely")
    void testEdgeCases() {
        assertThat(stemmer.stem(null)).isNull();
        assertThat(stemmer.stem("")).isEqualTo("");
        assertThat(stemmer.stem("a")).isEqualTo("a");
        assertThat(stemmer.stem("an")).isEqualTo("an");
    }
}
