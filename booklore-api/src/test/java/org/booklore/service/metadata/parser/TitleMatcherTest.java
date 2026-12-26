package org.booklore.service.metadata.parser;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TitleMatcherTest {

    @Test
    void matchesSameTitleWithSeriesNoiseOnTheCandidate() {
        assertThat(TitleMatcher.matches("Married Beauty Enjoys the Werewolf",
                "Married Beauty Enjoys the Werewolf: (Werewolf's Hot MILF Harem 2)")).isTrue();
        assertThat(TitleMatcher.matches("MILF Neighborhood: Part Two",
                "MILF Neighborhood: Part Two (The Alpha Society Book 2)")).isTrue();
    }

    @Test
    void numberWordsAndDigitsAgree() {
        assertThat(TitleMatcher.matches("Rock God: Part Three", "Rock God: Part 3")).isTrue();
    }

    @Test
    void differentVolumeOfTheSameSeriesDoesNotMatch() {
        assertThat(TitleMatcher.matches("Rock God: Part Three", "Rock God: Part Two")).isFalse();
        assertThat(TitleMatcher.matches("Rock God: Part Three", "Rock God")).isFalse();
        assertThat(TitleMatcher.matches("My Best Friend's Mom Has A Secret 3", "My Best Friend's Mom Has A Secret 2")).isFalse();
    }

    @Test
    void bundleDoesNotMatchOneOfItsBooks() {
        assertThat(TitleMatcher.matches("Rock God: Part Two", "Rock God: Parts One to Six")).isFalse();
        assertThat(TitleMatcher.matches("Stand-In Groom", "My Best Friend's Daughters: 3-Book Box Set")).isFalse();
        assertThat(TitleMatcher.matches("MILF Neighborhood: Part One", "MILF Neighborhood: Complete Books 1-5")).isFalse();
        assertThat(TitleMatcher.matches("Strikin' It Rich", "Mountain Man's Harem: Omnibus Edition")).isFalse();
        assertThat(TitleMatcher.matches("Succubus Sisterhood: Part One", "Succubus Sisterhood: The Bundle")).isFalse();
    }

    @Test
    void siblingsSharingTheSeriesNameAreToldApartByWhatsLeft() {
        // Four words of five agree, which is enough for the plain check...
        assertThat(TitleMatcher.matches("Princess Leia Orgasma: Galactic Slut", "Princess Leia Orgasma: Forest Slut")).isTrue();
        // ...but without the series name, "Galactic Slut" isn't "Forest Slut".
        assertThat(TitleMatcher.restMatchesWithout("Princess Leia Orgasma",
                "Princess Leia Orgasma: Galactic Slut", "Princess Leia Orgasma: Forest Slut")).isFalse();
        assertThat(TitleMatcher.restMatchesWithout("Sex Raider",
                "Laia Rios: Sex Raider - The Lust Idol", "Laia Rios: Sex Raider - Captured by the Amazons")).isFalse();
        assertThat(TitleMatcher.restMatchesWithout("Princess Leia Orgasma",
                "Princess Leia Orgasma: Galactic Slut", "Princess Leia Orgasma: Galactic Slut - Box Set Books 1-3")).isTrue();
        assertThat(TitleMatcher.restMatchesWithout("Princess Leia Orgasma",
                "Princess Leia Orgasma - Sexy Concubine", "Princess Leia Orgasma: Sexy Concubine")).isTrue();
    }

    @Test
    void titleThatIsJustTheSeriesNameLeavesNothingToCompare() {
        assertThat(TitleMatcher.restMatchesWithout("Princess Leia Orgasma",
                "Princess Leia Orgasma", "Princess Leia Orgasma: A Sexy Star Wars Parody")).isTrue();
        assertThat(TitleMatcher.restMatchesWithout("Targa Trilogy", "Origin Scroll", "Origin Scroll")).isTrue();
        assertThat(TitleMatcher.restMatchesWithout(null, "Galactic Slut", "Forest Slut")).isTrue();
    }

    @Test
    void unrelatedTitlesDoNotMatch() {
        assertThat(TitleMatcher.matches("Awakened by the Sultry Shifter", "Married Beauty Enjoys the Werewolf")).isFalse();
    }

    @Test
    void toleratesATypoAndFileNameNoise() {
        assertThat(TitleMatcher.matches("he Fallen Angel's Naughty Plan", "The Fallen Angel's Naughty Plan")).isTrue();
        assertThat(TitleMatcher.matches("Rock God Part Three Nick Storming", "Rock God: Part Three")).isTrue();
    }

    @Test
    void blankTitlesCannotBeJudgedAndMatch() {
        assertThat(TitleMatcher.matches(null, "Anything")).isTrue();
        assertThat(TitleMatcher.matches("Anything", " ")).isTrue();
    }

    @Test
    void boxSetWhoseTitleDoesNotSaySoMatchesBoxSetsOnly() {
        String wanted = "Princess Leia Orgasma: Galactic Slut";
        String boxSet = "Princess Leia Orgasma: Galactic Slut - Box Set Books 1-3";

        assertThat(TitleMatcher.matches(wanted, boxSet)).isFalse();
        assertThat(TitleMatcher.matches(wanted, boxSet, true)).isTrue();
        assertThat(TitleMatcher.matches(wanted, "Princess Leia Orgasma: Galactic Slut", true)).isTrue();
        assertThat(TitleMatcher.matches("Shaolin Sluts", "Shaolin Sluts: Spanking", true)).isFalse();
    }

    @Test
    void boxSetsAreComparedByNameNotByTheirBoxSetWording() {
        assertThat(TitleMatcher.matches("His Obsession: Box Set",
                "Cuckolded by his High School Sweetheart Volume Four: Box Set of Parts 10 - 12")).isFalse();
        assertThat(TitleMatcher.matches("G.I. Ho: Books 1 - 3", "G.I. Ho: Sex Toys of The Countess - Books 1-3")).isTrue();
        assertThat(TitleMatcher.matches("His Obsession: Box Set", "His Obsession: The Complete Series")).isTrue();
        assertThat(TitleMatcher.matches("Box Set", "Box Set")).isTrue();
    }

    @Test
    void aBookOfTheSameSeriesHasToMatchOnTheRestOfItsTitle() {
        // the plain check takes a sibling whose title is mostly the series name...
        assertThat(TitleMatcher.matches("Princess Leia Orgasma: Galactic Slut", "Princess Leia Orgasma: Forest Slut")).isTrue();
        // ...so Goodreads and Amazon check what's left without it, as Smashwords does
        assertThat(TitleMatcher.matchesBook("Princess Leia Orgasma: Galactic Slut", "Princess Leia Orgasma: Forest Slut", false,
                "Princess Leia Orgasma", null)).isFalse();
        assertThat(TitleMatcher.matchesBook("Princess Leia Orgasma: Galactic Slut", "Princess Leia Orgasma: Forest Slut", false,
                null, "Princess Leia Orgasma")).isFalse();
        assertThat(TitleMatcher.matchesBook("Princess Leia Orgasma: Forest Slut", "Princess Leia Orgasma: Forest Slut", false,
                "Princess Leia Orgasma")).isTrue();
        assertThat(TitleMatcher.matchesBook("Forest Slut", "Princess Leia Orgasma: Forest Slut", false, "Princess Leia Orgasma")).isTrue();
        assertThat(TitleMatcher.matchesBook("Princess Leia Orgasma", "Princess Leia Orgasma: A Sexy Star Wars Parody", false,
                "Princess Leia Orgasma")).isTrue();
        assertThat(TitleMatcher.matchesBook("Rock God: Part Three", "Rock God: Part Two", false, "Rock God")).isFalse();
    }

    @Test
    void aCandidateItsSourceMarksAsABoxSetIsOne() {
        assertThat(TitleMatcher.matches("Remy and the Monsters", "Remy and the Sex Monsters", false, false)).isTrue();
        assertThat(TitleMatcher.matches("Remy and the Monsters", "Remy and the Sex Monsters", false, true)).isFalse();
        assertThat(TitleMatcher.matches("Remy and the Monsters", "Remy and the Sex Monsters", true, true)).isTrue();
        assertThat(TitleMatcher.matches("Remy and the Sex Monsters", "Remy and the Sex Monsters", false, true)).isTrue();
    }
}
