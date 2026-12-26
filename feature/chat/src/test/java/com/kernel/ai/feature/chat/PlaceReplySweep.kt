package com.kernel.ai.feature.chat


/**
 * #2979 round 2 sweep data. Place names: street and business names built from command words, and NZ towns. Commands: ten
 * verbs crossed with ten objects, each one a command the router runs on its own.
 */
internal object PlaceReplySweep {
    private val commandWords = listOf(
        "Ring", "Call", "Phone", "Dial", "Note", "Text", "Email", "Message", "Remember", "Play", "Pause", "Start", "Open",
        "Time", "Alarm", "Weather", "Torch", "Set", "Turn", "Kill", "Delete", "Save", "Share", "Read", "Stop", "Cancel",
        "Mute", "Lock", "Wake", "Navigate",
    )
    private val streetSuffixes = listOf("Road", "Street", "Lane", "Avenue", "Drive", "Terrace", "Crescent")
    private val towns = listOf(
        "Taupo", "Tokoroa", "Kauwhata", "Whakatane", "Rotorua", "Hamilton", "Cambridge", "Te Awamutu", "Otorohanga",
        "Ohakune", "Waiuku", "Pukekohe", "Thames", "Coromandel", "Whitianga", "Tauranga", "Napier", "Hastings", "Gisborne",
        "Wairoa", "Masterton", "Carterton", "Featherston", "Martinborough", "Levin", "Foxton", "Feilding", "Dannevirke",
        "Waipukurau", "Wanganui", "Hawera", "Stratford", "Inglewood", "New Plymouth", "Nelson", "Blenheim", "Picton",
        "Kaikoura", "Greymouth", "Westport", "Hokitika", "Timaru", "Oamaru", "Alexandra", "Queenstown", "Wanaka",
        "Invercargill", "Gore", "Balclutha", "Dunedin", "Ashburton", "Rangiora", "Kaiapoi", "Wellington", "Porirua",
    )
    private val businessSuffixes = listOf("Cafe", "Restaurant")

    /** Place names that end in a place word, or are NZ towns. Every name here must be taken as the place. */
    val placeNames: List<String> = buildList {
        for (word in commandWords) for (suffix in streetSuffixes) add("$word $suffix")
        addAll(towns)
        for (word in commandWords.take(20)) for (suffix in businessSuffixes) add("$word $suffix")
    }

    private val verbs = listOf("call", "text", "email", "delete", "open", "turn on", "turn off", "set a timer for", "play", "remember to")
    private val objects = listOf("mum", "dad", "Sam", "5 minutes", "7am", "the torch", "all my alarms", "milk", "Spotify", "the lights")

    /** Commands said as the reply to a place question. Each must drop the question and run as its own command. */
    val commandReplies: List<String> = buildList { for (verb in verbs) for (obj in objects) add("$verb $obj") }
}
