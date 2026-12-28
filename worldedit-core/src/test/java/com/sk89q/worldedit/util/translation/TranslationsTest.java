/*
 * WorldEdit, a Minecraft world manipulation toolkit
 * Copyright (C) sk89q <http://www.sk89q.com>
 * Copyright (C) WorldEdit team and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.sk89q.worldedit.util.translation;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Validates the translations in the {@code translations} directory against the English source file.
 */
public class TranslationsTest {

    private static final Path TRANSLATIONS = Path.of("..", "translations");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\d+}");
    private static final Pattern INVALID_COLOR = Pattern.compile("&(?![0-9a-fk-or])");
    /**
     * Commands such as {@code //replace}, patterns and masks such as {@code #copy}, and links.
     */
    private static final Pattern SYNTAX = Pattern.compile("(?<![\\w/<.&:])//?[a-z][\\w-]*|#[a-z]\\w*|https?://[\\w./-]+");

    private static Map<String, String> load(Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file)) {
            return new Gson().fromJson(reader, new TypeToken<Map<String, String>>() {
            }.getType());
        }
    }

    private static Map<String, String> loadEnglish() throws IOException {
        return load(Path.of("src/main/resources/lang/strings.json"));
    }

    private static List<String> find(Pattern pattern, String message) {
        return pattern.matcher(message).results().map(MatchResult::group).toList();
    }

    private static List<String> links(String message) {
        return find(SYNTAX, message).stream().filter(text -> text.startsWith("http")).toList();
    }

    static List<String> translations() throws IOException {
        try (Stream<Path> files = Files.list(TRANSLATIONS)) {
            return files.filter(Files::isDirectory).map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    @ParameterizedTest
    @MethodSource("translations")
    public void matchesEnglishSource(String language) throws IOException {
        Map<String, String> english = loadEnglish();
        Map<String, String> translation = load(TRANSLATIONS.resolve(language).resolve("strings.json"));
        List<String> problems = new ArrayList<>();

        assertEquals(new TreeSet<>(english.keySet()), new TreeSet<>(translation.keySet()),
                language + " has different keys than the English file. Run './gradlew syncTranslations' to update it.");
        translation.forEach((key, message) -> {
            String source = english.get(key);
            if (!find(PLACEHOLDER, source).stream().sorted().toList().equals(find(PLACEHOLDER, message).stream().sorted().toList())) {
                problems.add(key + ": expected the placeholders " + find(PLACEHOLDER, source) + " but found " + message);
            }
            if (!find(SYNTAX, message).containsAll(find(SYNTAX, source))) {
                problems.add(key + ": expected " + find(SYNTAX, source) + " but found " + message);
            }
            if (!links(source).equals(links(message))) {
                problems.add(key + ": expected the links " + links(source) + " but found " + links(message));
            }
            if (INVALID_COLOR.matcher(message).find()) {
                problems.add(key + ": contains an invalid color code: " + message);
            }
            try {
                new MessageFormat(message.replace("'", "''")); // same as TranslationManager
            } catch (IllegalArgumentException e) {
                problems.add(key + ": " + e.getMessage());
            }
        });

        assertTrue(problems.isEmpty(), () -> language + " has problems:\n" + String.join("\n", problems));
    }

    @ParameterizedTest
    @MethodSource("translations")
    public void isUsedForItsLocale(String language) throws IOException {
        Locale locale = Locale.forLanguageTag(language);
        assertEquals(language, locale.toLanguageTag(), "Not a valid language code");
        // The files are in the 'lang' folder on a server
        TranslationManager manager = new TranslationManager(path -> TRANSLATIONS.resolve(path.substring("lang/".length())));

        Map<String, String> loaded = manager.getTranslationMap(locale);

        load(TRANSLATIONS.resolve(language).resolve("strings.json"))
                .forEach((key, message) -> assertEquals(message.replace("'", "''"), loaded.get(key), key));
    }

}
