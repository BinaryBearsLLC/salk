package com.binarybears.salk.core.domain

/**
 * Curated library of 120 offline-friendly conversation starters spanning writing, thinking,
 * cooking, learning, coding, travel, habits, and everyday decisions.
 */
object StarterPrompts {
    val all: List<String> = listOf(
        // Everyday writing & communication
        "Help me write a short note declining a meeting politely",
        "Draft a friendly follow-up email after a job interview",
        "Turn my rough bullet points into a clear two-paragraph update",
        "Write a polite message asking a neighbor to keep noise down",
        "Help me apologize sincerely without sounding defensive",
        "Rewrite a long paragraph so it reads cleanly in half the words",
        "Write a warm thank-you note to a mentor who helped me",
        "Draft a respectful message negotiating a later deadline",
        "Help me write a concise bio for a conference or portfolio",
        "Suggest five clear subject lines for an important announcement",
        "Write a calm, constructive reply to harsh feedback",
        "Help me outline a short toast for a friend's celebration",
        "Draft a clear out-of-office message with backup contacts",
        "Write a thoughtful message checking in on an old friend",
        "Turn a technical update into plain language for non-engineers",

        // Clear explanations & curiosity
        "Explain how vaccines work in plain English",
        "How does GPS know where I am without an internet connection?",
        "Explain compound interest with a simple real-world example",
        "Why does bread rise, and what changes with sourdough?",
        "Explain how noise-cancelling headphones silence background sound",
        "What is the difference between RAM, SSD storage, and CPU cache?",
        "Explain how mRNA differs from traditional vaccines",
        "Why do airplanes fly curved paths on a flat world map?",
        "Explain inflation and purchasing power without jargon",
        "How does end-to-end encryption keep private messages unreadable?",
        "Why do leaves change color in autumn?",
        "Explain how espresso extraction differs from pour-over coffee",
        "How do solar panels turn sunlight into usable electricity?",
        "Explain the difference between weather and climate clearly",
        "How does a lithium-ion battery age, and how do I make it last?",
        "Explain how public-key cryptography works using an everyday analogy",
        "Why does music trigger strong memories and emotions?",
        "Explain the greenhouse effect in three simple steps",
        "How do submarines dive and resurface safely?",
        "Explain what makes a strong passphrase harder to crack than a short password",

        // Cooking & pantry ideas
        "Give me three quick weeknight dinners from pantry staples",
        "Plan a simple 20-minute vegetarian pasta dinner",
        "Suggest five healthy high-protein breakfasts I can prep ahead",
        "How do I rescue a soup or sauce that turned out too salty?",
        "Give me a crisp guide to seasoning and roasting any vegetable",
        "Suggest three easy lunches I can pack without a microwave",
        "Help me plan a balanced three-day grocery list on a budget",
        "What can I substitute for buttermilk, eggs, or heavy cream?",
        "Give me a step-by-step method for fluffy rice every time",
        "Suggest four quick dips or snacks for unexpected guests",
        "How do I balance sweet, salty, sour, and fat in home cooking?",
        "Give me three one-pan meals with minimal cleanup",
        "Suggest five creative ways to use leftover roasted chicken or beans",
        "How do I make crispy pan-seared tofu that actually tastes great?",
        "Plan a cozy Sunday dinner menu with a simple dessert",

        // Decisions, planning & productivity
        "Help me weigh the pros and cons of a big decision calmly",
        "Break a daunting weekend project into five 30-minute steps",
        "Design a realistic evening wind-down routine for better sleep",
        "Help me prioritize my top three tasks when everything feels urgent",
        "Create a 15-minute morning reset checklist I'll actually stick to",
        "Give me a simple weekly review template to stay organized",
        "Help me prepare five thoughtful questions to ask in an interview",
        "Build a packing checklist for a 4-day carry-on trip",
        "Suggest practical ways to stop doomscrolling before bed",
        "Help me structure a 10-minute presentation so it stays memorable",
        "Create a realistic study plan for an exam two weeks away",
        "Give me a framework to decide whether to buy, rent, or wait",
        "Help me declutter my workspace in one focused hour",
        "Draft a simple agenda for a productive 25-minute team sync",
        "Suggest ways to protect two hours of deep work each day",

        // Learning, languages & mental models
        "Quiz me on five useful Italian phrases for ordering food",
        "Teach me the Pareto principle and where it actually breaks down",
        "Give me five Spanish travel phrases with pronunciation tips",
        "Explain the Feynman technique and help me apply it to a topic",
        "Introduce three classic logical fallacies with everyday examples",
        "Help me practice French conversation at a café",
        "Explain opportunity cost and sunk cost fallacy simply",
        "Suggest a 10-minute daily habit to build vocabulary in a new language",
        "Give me three memory techniques for remembering names",
        "Explain first-principles thinking with a practical example",
        "Compare stoic and modern approaches to handling stress",
        "Explain what Bayes' theorem means in everyday decision-making",
        "Help me design flashcards that actually test understanding",
        "Teach me five common Japanese politeness phrases for visitors",
        "Explain how spaced repetition keeps knowledge fresh long-term",

        // Coding, tech & troubleshooting
        "Compare SQLite and JSON files for local-first mobile apps",
        "Explain async/await and coroutines with a kitchen analogy",
        "Give me a clean Git checklist before opening a pull request",
        "Explain the difference between REST, GraphQL, and WebSockets",
        "Help me design a clear README for an open-source project",
        "What are the most common causes of mobile battery drain in apps?",
        "Explain Big-O notation with everyday search examples",
        "Give me a quick mental checklist for debugging a flaky test",
        "Explain why immutability reduces bugs in UI state management",
        "Compare symmetric and asymmetric encryption in practical terms",
        "Help me write a clean regex to validate dates or filenames",
        "Explain how memory-mapped files (mmap) work on mobile OSes",
        "What makes an API ergonomic and hard to misuse?",
        "Suggest five keyboard shortcuts every developer should learn",
        "Explain how DNS translates a domain name into an IP address",

        // Creativity, writing & reflection
        "Give me three unexpected story premises set in a coastal town",
        "Help me brainstorm ten crisp, memorable names for a side project",
        "Ask me five reflective questions to wrap up this month",
        "Suggest three creative ways to spend a rainy afternoon offline",
        "Help me outline a short personal essay about a turning point",
        "Give me a 5-minute journaling prompt to clear my head",
        "Invent a fun trivia round of five general-knowledge questions",
        "Help me write a vivid opening paragraph for a short mystery",
        "Suggest five screen-free hobbies I can try this weekend",
        "Give me three thought experiments to debate with friends at dinner",

        // Fitness, travel & everyday life
        "Design a 15-minute no-equipment mobility routine for desk workers",
        "Plan a relaxed 48-hour walking itinerary for exploring a new city",
        "Give me a beginner-friendly 4-week running progression plan",
        "Suggest simple stretches for neck and shoulder tension",
        "How do I adjust to a 6-hour time zone change with less jet lag?",
        "Create a simple monthly personal budget split using percentages",
        "Give me a quick guide to caring for low-light indoor houseplants",
        "Suggest five ways to improve home Wi-Fi coverage without new gear",
        "Help me prepare an emergency home kit checklist",
        "Give me a calm breathing exercise to reset focus in two minutes",
    )

    /** Returns [count] unique prompts starting at [offset], wrapping seamlessly around [all]. */
    fun slice(offset: Int, count: Int = 3, pool: List<String> = all): List<String> {
        if (pool.isEmpty() || count <= 0) return emptyList()
        val n = pool.size
        val safeCount = minOf(count, n)
        val start = ((offset % n) + n) % n
        return List(safeCount) { i -> pool[(start + i) % n] }
    }
}
