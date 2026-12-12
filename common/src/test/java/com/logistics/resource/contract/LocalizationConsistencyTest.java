package com.logistics.resource.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonReader;
import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Keeps {@code ja_jp.json} in lockstep with {@code en_us.json}: same key set, no blank values,
 * no duplicate keys, and format placeholders a Japanese string can be substituted into without
 * throwing at render time.
 *
 * <p>A missing or added key in either file fails the key-set check, so a new English entry cannot
 * ship without its Japanese translation. Proper nouns and abbreviations that legitimately read
 * the same in both languages are not flagged: identical values are allowed everywhere.
 */
@DisplayName("Localization consistency")
class LocalizationConsistencyTest {

    /** java.util.Formatter conversions, minus flags/width; indexed or plain argument references. */
    private static final Pattern FORMAT_SPECIFIER =
        Pattern.compile("%(\\d+\\$)?[-#+ 0,(<]*\\d*(\\.\\d+)?([a-zA-Z%])");

    private static final Pattern FORMATTING_CODE = Pattern.compile("§(.)");

    @Test
    @DisplayName("en_us and ja_jp have exactly the same keys")
    void keySetsMatch() {
        Set<String> englishOnly = new TreeSet<>(english().keySet());
        englishOnly.removeAll(japanese().keySet());
        Set<String> japaneseOnly = new TreeSet<>(japanese().keySet());
        japaneseOnly.removeAll(english().keySet());

        assertThat(englishOnly)
            .as("keys present in en_us.json but missing from ja_jp.json; "
                + "add a Japanese translation for each new English key")
            .isEmpty();
        assertThat(japaneseOnly)
            .as("keys present in ja_jp.json but not in en_us.json; remove them or add the English source")
            .isEmpty();
    }

    @Test
    @DisplayName("no translation value is empty or blank")
    void noBlankValues() {
        assertThat(blankKeys(english())).as("blank values in en_us.json").isEmpty();
        assertThat(blankKeys(japanese())).as("blank values in ja_jp.json").isEmpty();
    }

    @Test
    @DisplayName("lang files have no duplicate keys")
    void noDuplicateKeys() {
        assertThat(duplicateKeys(enFile())).as("duplicate keys in en_us.json").isEmpty();
        assertThat(duplicateKeys(jaFile())).as("duplicate keys in ja_jp.json").isEmpty();
    }

    @Test
    @DisplayName("format placeholders are compatible between en_us and ja_jp")
    void formatPlaceholdersMatch() {
        List<String> mismatched = new ArrayList<>();
        for (Map.Entry<String, String> entry : english().entrySet()) {
            String japaneseValue = japanese().get(entry.getKey());
            if (japaneseValue == null) {
                continue; // reported by keySetsMatch
            }
            List<String> englishSpecifiers = specifiers(entry.getValue());
            List<String> japaneseSpecifiers = specifiers(japaneseValue);
            if (!englishSpecifiers.equals(japaneseSpecifiers)) {
                mismatched.add(entry.getKey() + ": en " + englishSpecifiers + " vs ja " + japaneseSpecifiers);
            }
        }
        assertThat(mismatched)
            .as("format specifier mismatch — a mismatching count, type, or argument index throws "
                + "or misrenders when the string is formatted in game")
            .isEmpty();
    }

    @Test
    @DisplayName("Minecraft formatting codes are preserved in ja_jp")
    void formattingCodesPreserved() {
        List<String> mismatched = new ArrayList<>();
        for (Map.Entry<String, String> entry : english().entrySet()) {
            String japaneseValue = japanese().get(entry.getKey());
            if (japaneseValue == null) {
                continue; // reported by keySetsMatch
            }
            List<String> englishCodes = formattingCodes(entry.getValue());
            List<String> japaneseCodes = formattingCodes(japaneseValue);
            if (!englishCodes.equals(japaneseCodes)) {
                mismatched.add(entry.getKey() + ": en " + englishCodes + " vs ja " + japaneseCodes);
            }
        }
        assertThat(mismatched)
            .as("§ formatting code mismatch — dropped or added codes change how the string renders")
            .isEmpty();
    }

    private static Set<String> blankKeys(Map<String, String> translations) {
        Set<String> blank = new TreeSet<>();
        for (Map.Entry<String, String> entry : translations.entrySet()) {
            if (entry.getValue().isBlank()) {
                blank.add(entry.getKey());
            }
        }
        return blank;
    }

    /**
     * Format specifiers as a sorted multiset of {@code argumentIndex:type} pairs. Plain specifiers
     * resolve to sequential argument indexes, so {@code "%s / %s"} and its indexed equivalent
     * {@code "%1$s / %2$s"} compare equal, reordered indexed references compare equal, and count,
     * conversion type, or argument index mismatches still fail. {@code %%} is excluded.
     */
    private static List<String> specifiers(String value) {
        List<String> found = new ArrayList<>();
        int implicit = 0;
        Matcher matcher = FORMAT_SPECIFIER.matcher(value);
        while (matcher.find()) {
            String conversion = matcher.group(3);
            if ("%".equals(conversion) || "n".equals(conversion)) {
                continue;
            }
            String index = matcher.group(1);
            if (index != null) {
                // Explicit argument reference: "%2$s" -> "2:s"
                found.add(index.substring(0, index.length() - 1) + ":" + conversion);
            } else {
                implicit++;
                found.add(implicit + ":" + conversion);
            }
        }
        return found.stream().sorted().toList();
    }

    private static List<String> formattingCodes(String value) {
        List<String> found = new ArrayList<>();
        Matcher matcher = FORMATTING_CODE.matcher(value);
        while (matcher.find()) {
            found.add(matcher.group(1));
        }
        return found.stream().sorted().toList();
    }

    /** Streaming duplicate-key detection: Gson's object model silently collapses repeats. */
    private static Set<String> duplicateKeys(Path file) {
        Set<String> seen = new TreeSet<>();
        Set<String> duplicates = new TreeSet<>();
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            JsonReader reader = new JsonReader(new StringReader(text));
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if (!seen.add(name)) {
                    duplicates.add(name);
                }
                reader.skipValue();
            }
            reader.endObject();
        } catch (IOException e) {
            throw new UncheckedIOException("could not read " + file, e);
        }
        return duplicates;
    }

    private static Path enFile() {
        return ResourceFiles.assetRoot().resolve("lang").resolve("en_us.json");
    }

    private static Path jaFile() {
        return ResourceFiles.assetRoot().resolve("lang").resolve("ja_jp.json");
    }

    private static Map<String, String> english() {
        return translations(enFile());
    }

    private static Map<String, String> japanese() {
        return translations(jaFile());
    }

    private static Map<String, String> translations(Path file) {
        JsonObject json = ResourceFiles.parse(file);
        Map<String, String> translations = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
            translations.put(entry.getKey(), entry.getValue().getAsString());
        }
        return translations;
    }
}
