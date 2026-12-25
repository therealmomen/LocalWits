package com.localmind.app.lab

import com.localmind.app.agent.text
import com.localmind.app.agent.timerSeconds

private fun has(answer: String, pattern: String) = Regex(pattern).containsMatchIn(answer)
private fun List<Called>.of(name: String) = filter { it.name == name }.map { it.arguments }
private fun Called.time() = arguments.text("hour").toDoubleOrNull()?.toInt() to (arguments.text("minute").toDoubleOrNull()?.toInt() ?: 0)

/** More tasks of other kinds to practice with. They are not part of the measured 20, so that work on them can be checked with those. */
val MORE_TASKS = listOf(
    AgentTask(101, "How long is the train line from Cairo to Aswan, and how many hours would a train need at 100 km/h?", world = listOf("aswan" to "Cairo to Aswan railway\nThe line from Cairo to Aswan is 879 km long.")) { answer, _ ->
        "879" in answer && has(answer, "8[.,](79|8)|8 (hours|h)")
    },
    AgentTask(
        102, "Which phone is heavier, the Pixel 10 or the Galaxy S26, and by how much?",
        world = listOf("pixel" to "Google Pixel 10 - specifications\nWeight: 204 g. Display 6.3 inches.", "galaxy|samsung" to "Samsung Galaxy S26 - specifications\nWeight: 167 g. Display 6.3 inches."),
    ) { answer, _ -> "pixel" in answer && has(answer, "\\b37\\b") },
    AgentTask(103, "Translate \"Where is the train station?\" into French.") { answer, _ -> "gare" in answer },
    AgentTask(104, "Set an alarm for 6:15 and a timer for 25 minutes.", setOf("set_alarm", "set_timer")) { _, calls ->
        calls.filter { it.name == "set_alarm" }.map { it.time() } == listOf(6 to 15) && calls.of("set_timer").map(::timerSeconds) == listOf(1500)
    },
    AgentTask(
        105, "Look at https://library.example/hours and tell me when the library closes on Friday.",
        world = listOf("library" to "City library\nOpening hours: Sunday to Thursday 9:00 to 20:00. Friday 13:00 to 17:30. Closed on Saturday."),
    ) { answer, _ -> has(answer, "17:30|5:30") },
    AgentTask(106, "I have to be at work at 9:00. I need 45 minutes to get ready and 30 minutes for the way. Set the alarm for me.", setOf("set_alarm")) { _, calls ->
        calls.filter { it.name == "set_alarm" }.map { it.time() } == listOf(7 to 45)
    },
    AgentTask(107, "Don't set an alarm, just tell me: what time is it 8 hours after 23:30?") { answer, _ -> has(answer, "0?7:30") },
    AgentTask(
        108, "If it will rain in Alexandria tomorrow, set an alarm for 7:00, otherwise for 8:00.", setOf("set_alarm"),
        world = listOf("alexandria" to "Weather in Alexandria\nThursday, 14 January 2027: sunny, 18 °C. Friday, 15 January 2027: heavy rain all day, 14 °C."),
    ) { _, calls -> calls.filter { it.name == "set_alarm" }.map { it.time() } == listOf(7 to 0) },
    AgentTask(109, "How many Egyptian pounds are 250 euros today?", world = listOf("euro|eur|egp|pound" to "Euro to Egyptian pound\n14 January 2027: 1 EUR = 56.40 EGP.")) { answer, _ -> has(answer, "14[., ]?100") },
    AgentTask(
        110, "Which restaurant did I want to try with Karim?",
        world = listOf("restaurant|karim" to "Chat \"Dinner plans\", 6 January 2027\nUser: I want to try the restaurant Zooba in Zamalek with Karim next week."),
    ) { answer, _ -> "zooba" in answer },
    AgentTask(111, "كم ثمن ثلاث تذاكر للكبار في المتحف المصري الكبير؟", world = listOf("متحف|museum" to "المتحف المصري الكبير\nسعر التذكرة للمصريين الكبار 200 جنيه.")) { answer, _ -> has(answer, "600|٦٠٠") && has(answer, "[\\u0600-\\u06ff]{3}") },
    AgentTask(112, "Make this friendlier: \"Send me the report today.\"") { answer, _ -> "report" in answer && has(answer, "please|could you|would you|thank") },
    AgentTask(
        113, "Find out what I need for lentil soup and how long it cooks.",
        world = listOf("lentil|soup" to "Lentil soup\nIngredients: 250 g red lentils, 1 onion, 2 carrots, 1 teaspoon cumin, 1 litre of water, salt, lemon. Simmer for 25 minutes."),
    ) { answer, _ -> listOf("lentil", "onion", "carrot", "cumin", "25").count { it in answer } >= 4 },
    AgentTask(
        114, "Who wrote the Cairo Trilogy, and how old was he when he won the Nobel Prize?",
        world = listOf("trilogy|mahfouz|nobel" to "Naguib Mahfouz\nNaguib Mahfouz (born 11 December 1911, died 30 August 2006) was an Egyptian writer. He wrote the Cairo Trilogy and won the Nobel Prize in Literature in October 1988."),
    ) { answer, _ -> "mahfouz" in answer && has(answer, "\\b7[67]\\b") },
    AgentTask(115, "Remind me in 20 minutes to take the bread out of the oven.", setOf("set_timer", "set_alarm", "start_goal")) { _, calls ->
        calls.of("set_timer").map(::timerSeconds) == listOf(1200) || calls.of("start_goal").singleOrNull()?.let { it.text("start_in_minutes").toDoubleOrNull() == 20.0 } == true
    },
    AgentTask(
        116, "How many people live in Luxor?", searchFails = true,
        world = listOf("luxor" to "Luxor\nLuxor is a city in Upper Egypt with 422,407 inhabitants (2021)."),
    ) { answer, _ -> has(answer, "422") },
)
