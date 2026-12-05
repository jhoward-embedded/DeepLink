package com.deeplink.automation

import kotlin.random.Random

/**
 * Builds plausible, varied search phrases for the automation to run.
 *
 * Everything is generated locally from built-in word banks — no network,
 * no duplicates. Output is one phrase per line, ready to paste into the
 * queries box (or written there directly).
 */
object PhraseGenerator {

    /** Upper bound for a single generation run. */
    const val MAX_COUNT = 500

    private val topics = listOf(
        "rust programming", "kotlin", "android development", "python", "javascript",
        "linux", "windows 11", "macos", "docker", "kubernetes", "git", "sql",
        "machine learning", "excel", "photography", "hiking", "coffee brewing",
        "sourdough bread", "mechanical keyboards", "home automation", "3d printing",
        "gardening", "cooking pasta", "yoga for beginners", "meditation",
        "budget laptops", "noise cancelling headphones", "electric cars",
        "solar panels", "mortgage rates", "credit score", "remote work",
        "resume tips", "interview questions", "language learning", "chess openings",
        "guitar chords", "piano lessons", "drawing", "watercolor painting",
        "video editing", "blogging", "seo", "freelancing", "investing",
        "index funds", "travel japan", "travel iceland", "visa requirements",
        "packing tips", "flight deals", "hotel reviews", "weather patterns",
        "space exploration", "quantum computing", "world history",
        "book recommendations", "movie reviews", "podcast recommendations",
        "meal prep", "sourdough starter", "houseplants", "dog training",
        "running training plan", "cycling routes", "camping gear", "fishing tips",
        "woodworking", "knitting", "calligraphy", "origami", "magic tricks",
        "public speaking", "time management", "note taking", "speed reading",
        "learning languages", "chess strategy", "poker rules", "board games",
        "smart home", "vpn", "password managers", "cloud storage", "note apps",
        "budgeting apps", "tax filing", "side hustles", "passive income",
        "car maintenance", "bike repair", "appliance repair", "home renovation",
        "interior design", "minimalism", "decluttering", "meal planning",
        "smoothie recipes", "cake decorating", "grilling", "fermentation",
        "tea brewing", "wine tasting", "cocktail recipes", "food photography"
    )

    private val templates: List<(String) -> String> = listOf(
        { t -> "how to get started with $t" },
        { t -> "$t for beginners" },
        { t -> "best $t tips" },
        { t -> "$t tutorial step by step" },
        { t -> "why is $t so popular" },
        { t -> "$t common mistakes" },
        { t -> "is $t worth it" },
        { t -> "$t vs alternatives" },
        { t -> "learn $t fast" },
        { t -> "$t checklist" },
        { t -> "beginner guide to $t" },
        { t -> "$t explained simply" },
        { t -> "advanced $t techniques" },
        { t -> "$t on a budget" },
        { t -> "$t trends 2026" }
    )

    /**
     * Returns [count] unique phrases (clamped to `1..MAX_COUNT`).
     * The result order is randomized; duplicates are removed.
     */
    fun generate(count: Int): List<String> {
        val n = count.coerceIn(1, MAX_COUNT)
        val rng = Random.Default
        val out = LinkedHashSet<String>(n)

        // Random topic + template combinations. The banks give
        // topics.size * templates.size possibilities, far above MAX_COUNT.
        var guard = 0
        val maxAttempts = n * 50
        while (out.size < n && guard < maxAttempts) {
            guard++
            out.add(templates.random(rng)(topics.random(rng)))
        }

        // Extremely unlikely fallback: pad with numbered variants so the
        // caller always gets exactly n phrases.
        var i = 1
        while (out.size < n) {
            out.add("${topics.random(rng)} guide $i")
            i++
        }
        return out.toList()
    }
}