package app.varesa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateDetectorTest {

    private fun entity(
        id: String,
        provider: ProviderId,
        remoteId: String,
        title: String,
        kind: ContentEntityKind = ContentEntityKind.ANIME
    ): ContentEntity =
        ContentEntity(
            id = ContentEntityId(id),
            kind = kind,
            display = EntityDisplayMetadata(title = title),
            externalIds = setOf(ProviderQualifiedId(provider, remoteId))
        )

    private val kitsu = ProviderId("kitsu")
    private val commons = ProviderId("commons")

    @Test
    fun noDuplicatesWhenAllTitlesAreDistinct() {
        val entities = listOf(
            entity("1", kitsu, "k1", "Naruto"),
            entity("2", kitsu, "k2", "One Piece"),
            entity("3", commons, "c1", "Hunter x Hunter")
        )

        val groups = DuplicateDetector().detectDuplicates(entities)

        assertTrue(groups.isEmpty())
    }

    @Test
    fun sameNormalizedTitleAcrossProvidersFormsOneGroup() {
        val narutoKitsu = entity("1", kitsu, "k1", "Naruto")
        val narutoCommons = entity("2", commons, "c1", "Naruto")

        val groups = DuplicateDetector().detectDuplicates(listOf(narutoKitsu, narutoCommons))

        assertEquals(1, groups.size)
        assertEquals("Same normalized title: naruto", groups[0].reason)
        assertEquals(narutoKitsu, groups[0].primary)
        assertEquals(1, groups[0].matches.size)

        val match = groups[0].matches[0]
        assertEquals(narutoCommons, match.entity)
        assertEquals(commons, match.providerId)
        assertEquals("c1", match.remoteId)
        assertEquals(1.0f, match.confidence, 0.001f)
        assertNotNull(match.evidence)
        assertTrue(match.evidence.contains("naruto"))
    }

    @Test
    fun punctuationAndCaseAreIgnoredWhenNormalizingTitles() {
        val shippuden = entity("1", kitsu, "k1", "Naruto: Shippuden!")
        val shippudenCommons = entity("2", commons, "c1", "naruto shippuden")

        val groups = DuplicateDetector().detectDuplicates(listOf(shippuden, shippudenCommons))

        assertEquals(1, groups.size)
        assertEquals(1.0f, groups[0].matches[0].confidence, 0.001f)
    }

    @Test
    fun partialTitleOverlapYieldsLowerConfidence() {
        val naruto = entity("1", kitsu, "k1", "Naruto")
        val narutoShippuden = entity("2", commons, "c1", "Naruto Shippuden")

        // Partial title overlap is a potential match, not a confirmed duplicate.
        val groups = DuplicateDetector().detectPotentialDuplicates(listOf(naruto, narutoShippuden))

        assertEquals(1, groups.size)
        val match = groups[0].matches[0]
        assertEquals(commons, match.providerId)
        assertEquals("c1", match.remoteId)
        assertTrue("Confidence should be > 0 and < 1 for partial overlap, got ${match.confidence}",
            match.confidence > 0f && match.confidence < 1f)
    }

    @Test
    fun partialTitleOverlapIsNotAConfirmedDuplicate() {
        val naruto = entity("1", kitsu, "k1", "Naruto")
        val narutoShippuden = entity("2", commons, "c1", "Naruto Shippuden")

        // Confirmed duplicates require an exact normalized title match.
        assertTrue(DuplicateDetector().detectDuplicates(listOf(naruto, narutoShippuden)).isEmpty())
    }

    @Test
    fun completelyDifferentTitlesDoNotMatch() {
        val naruto = entity("1", kitsu, "k1", "Naruto")
        val genshin = entity("2", commons, "c1", "Genshin Impact")

        val groups = DuplicateDetector().detectDuplicates(listOf(naruto, genshin))

        assertTrue(groups.isEmpty())
    }

    @Test
    fun threeProvidersForSameTitleFormOneGroupWithTwoMatches() {
        val a = entity("1", kitsu, "k1", "Cowboy Bebop")
        val b = entity("2", commons, "c1", "cowboy bebop")
        val c = entity("3", ProviderId("anilist"), "al1", "Cowboy Bebop")

        val groups = DuplicateDetector().detectDuplicates(listOf(a, b, c))

        assertEquals(1, groups.size)
        assertEquals(a, groups[0].primary)
        assertEquals(2, groups[0].matches.size)
        assertEquals(listOf(commons, ProviderId("anilist")),
            groups[0].matches.map { it.providerId })
        assertEquals(listOf("c1", "al1"),
            groups[0].matches.map { it.remoteId })
    }

    @Test
    fun duplicateGroupPreservesProviderAndRemoteIdForEachMatch() {
        val kitsuEntity = entity("1", kitsu, "kitsu-42", "Fullmetal Alchemist")
        val commonsEntity = entity("2", commons, "commons-FMAB", "fullmetal alchemist")

        val groups = DuplicateDetector().detectDuplicates(listOf(kitsuEntity, commonsEntity))

        val match = groups[0].matches[0]
        assertEquals(commons, match.providerId)
        assertEquals("commons-FMAB", match.remoteId)
        assertEquals(commonsEntity, match.entity)
    }

    @Test
    fun outputIsDeterministicForSameInputOrder() {
        val entities = listOf(
            entity("1", kitsu, "k1", "Naruto"),
            entity("2", commons, "c1", "naruto"),
            entity("3", kitsu, "k2", "One Piece"),
            entity("4", commons, "c2", "one piece")
        )

        val first = DuplicateDetector().detectDuplicates(entities)
        val second = DuplicateDetector().detectDuplicates(entities)

        assertEquals(first, second)
    }

    @Test
    fun emptyListReturnsNoGroups() {
        assertTrue(DuplicateDetector().detectDuplicates(emptyList()).isEmpty())
    }

    @Test
    fun singleEntityReturnsNoGroups() {
        assertTrue(DuplicateDetector().detectDuplicates(listOf(entity("1", kitsu, "k1", "Naruto"))).isEmpty())
    }

    // ---- Potential duplicates ----

    @Test
    fun exactMatchesAreNotReportedAsPotentialDuplicates() {
        val narutoKitsu = entity("1", kitsu, "k1", "Naruto")
        val narutoCommons = entity("2", commons, "c1", "naruto")

        assertTrue(DuplicateDetector().detectPotentialDuplicates(listOf(narutoKitsu, narutoCommons)).isEmpty())
    }

    @Test
    fun potentialDuplicatePreservesProviderAndRemoteId() {
        val naruto = entity("1", kitsu, "kitsu-42", "Naruto")
        val shippuden = entity("2", commons, "commons-SS", "Naruto Shippuden")

        val groups = DuplicateDetector().detectPotentialDuplicates(listOf(naruto, shippuden))

        assertEquals(1, groups.size)
        val match = groups[0].matches[0]
        assertEquals(commons, match.providerId)
        assertEquals("commons-SS", match.remoteId)
        assertEquals(shippuden, match.entity)
    }

    @Test
    fun differentEntityKindsAreNotMatchedAsPotentialDuplicates() {
        val narutoAnime = entity("1", kitsu, "k1", "Naruto", kind = ContentEntityKind.ANIME)
        val narutoCharacter = entity("2", commons, "c1", "Naruto Shippuden", kind = ContentEntityKind.GENSHIN_CHARACTER)

        assertTrue(DuplicateDetector().detectPotentialDuplicates(listOf(narutoAnime, narutoCharacter)).isEmpty())
    }

    @Test
    fun completelyDifferentTitlesHaveNoPotentialMatch() {
        val naruto = entity("1", kitsu, "k1", "Naruto")
        val genshin = entity("2", commons, "c1", "Genshin Impact")

        assertTrue(DuplicateDetector().detectPotentialDuplicates(listOf(naruto, genshin)).isEmpty())
    }

    @Test
    fun entityIsNotMatchedAgainstItself() {
        val naruto = entity("1", kitsu, "k1", "Naruto Shippuden")

        assertTrue(DuplicateDetector().detectPotentialDuplicates(listOf(naruto)).isEmpty())
    }

    @Test
    fun potentialDuplicatesAreDeterministicForSameInputOrder() {
        val entities = listOf(
            entity("1", kitsu, "k1", "Naruto"),
            entity("2", commons, "c1", "Naruto Shippuden"),
            entity("3", kitsu, "k2", "One Piece"),
            entity("4", commons, "c2", "One Piece Film")
        )

        val first = DuplicateDetector().detectPotentialDuplicates(entities)
        val second = DuplicateDetector().detectPotentialDuplicates(entities)

        assertEquals(first, second)
    }

    @Test
    fun potentialDuplicatesConfidenceIsBelowOne() {
        val naruto = entity("1", kitsu, "k1", "Naruto")
        val shippuden = entity("2", commons, "c1", "Naruto Shippuden")

        val groups = DuplicateDetector().detectPotentialDuplicates(listOf(naruto, shippuden))

        assertEquals(1, groups.size)
        groups.first().matches.forEach { match ->
            assertTrue("Confidence must be below 1.0 for fuzzy candidates, got ${match.confidence}",
                match.confidence < 1.0f)
            assertTrue("Confidence must be above zero, got ${match.confidence}",
                match.confidence > 0f)
        }
    }
}
