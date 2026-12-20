package com.lastwave.app.ui.settings

/**
 * The longer explanation behind a JellyWave setting, shown when you hold its row. Looked up by the row's title so the cards
 * that already exist don't each need a new argument; rows without an entry show their own subtitle in full instead.
 */
internal object SettingHelp {
    fun of(title: String): String? = HELP[title]

    private val HELP = mapOf(
        "Auto quality" to "Streams the original file when that helps (on Wi-Fi, a wired or USB output) and drops to 320 kbps on mobile data or Bluetooth, where lossless can't be heard or just burns data. Turn it off to pick one quality yourself.",
        "Streaming quality" to "The quality songs are streamed at from your Jellyfin server. Lower numbers make the server convert the song first, which saves data but loses detail. Only used when Auto quality is off.",
        "Download quality" to "What new downloads are saved as. Original keeps the file exactly as it is on the server; MP3 options make smaller files. Songs you already downloaded aren't changed.",
        "Download on Wi-Fi only" to "Downloads wait until you're on Wi-Fi instead of using mobile data. Turn it off to let downloads run anywhere.",
        "Delete all downloads" to "Removes every downloaded album and playlist from this phone to free the space. Nothing on your Jellyfin server is touched, and you can download again later.",
        "Sign out of Jellyfin" to "Signs this phone out of your server. Downloaded songs stay on the phone and still play offline.",
        "DroppedNeedle" to "Connect a DroppedNeedle server to ask for albums that aren't in your library yet. Requests show up in the app while they download.",
        "Your requests" to "Shows how far along the albums you've asked for are.",
        "Lyric annotations" to "A free Genius token lets Behind the song show what lyrics mean, as written by other listeners, and the story behind a song. Without it you still get credits and repeated words.",
        "Get the story ready on Wi-Fi" to "Looks up the credits and story of the playing and next few songs ahead of time, so Behind the song opens instantly and works offline. Skipped when Data saver is on.",
        "Explain queued songs on Wi-Fi" to "Asks Gemini what the playing and next few songs mean in advance, so the explanation is ready when you open it. Uses your free Gemini allowance, and nothing runs while Data saver is on.",
        "On this phone when offline" to "With no connection, the phone's own model writes the explanations ahead of time. It is slow and uses battery, so it only runs while you're offline.",
        "Explain lyrics on this phone" to "Downloads a small AI model (about 550 MB) that runs on the phone itself. It adds an Explain this song button to Behind the song, works with no connection, and sends nothing anywhere.",
        "Also use it for small jobs" to "Lets the phone model guess genres for songs with no tag, tag a song's mood for the DJ, and understand loosely worded voice commands like \"something sad but not slow\". Runs only when the phone has memory to spare.",
        "Write DJ and radio lines with it" to "The phone model rewrites the DJ's category announcements and the radio host's song introductions in fresh words. If it's too slow, the normal line plays, so nothing is delayed.",
        "Delete the model" to "Removes the downloaded model and the explanations it saved, freeing the space. You can download it again any time.",
        "What I've learned" to "What the app has picked up from your listening: how often you play, skip and repeat songs, and what suits each time and place. It orders shuffle, radio and the DJ's picks. Everything stays on this phone and your own server.",
        "Endless radio plays from" to "Where the radio takes its next songs once your queue runs out: your library, YouTube Music, or a mix. Downloads are used automatically when you're offline.",
        "Sync with other devices" to "Shares your plays, thumbs and forgotten songs through your Jellyfin server so every device learns from all of your listening.",
        "Start learning again" to "Makes suggestions and shuffle forget what they learned about you. Your listening stats are kept.",
        "Record trips" to "Records your journeys with GPS: a trip starts when you move away from where you were standing and is saved when you stop for a few minutes. GPS only runs while you're moving, and it pauses on Low power. Routes stay on the phone and show on the Home map, where you can name them and play the songs you listened to.",
        "Keep music for my usual trips" to "When you make the same labelled trip regularly (like To work), downloads its soundtrack plus songs it expects you to want shortly before you usually leave. Only on unmetered Wi-Fi, never on Low power or Data saver.",
        "Delete all trips" to "Removes every recorded route from the phone. Your plays and listening history are kept.",
        "Data usage" to "How much data this app used today and over time, split between Wi-Fi and mobile data. It only counts this app, so it can differ from your phone's own totals.",
        "Low power" to "Pauses background work that uses battery: predicting what you'll want, preloading explanations, trip recording and syncs. Automatic turns on when the battery is low or Android's battery saver is on.",
        "Data saver" to "Stops background downloads, preloading and artwork fetching on mobile data. Songs you play still stream. Off, only on mobile data, or always.",
        "Follow Android's Data Saver" to "Turns this on whenever Android's own Data Saver is on and you're on a metered connection.",
        "DJ voice" to "Choose who speaks as the DJ and radio host (the phone's voice or a natural voice), how loud, and how often.",
        "Player look" to "How the Now Playing header and buttons look: coloured header, glass strips, the mic, the review flag, and where the DJ bar sits.",
        "Lyrics in Android Auto" to "Shows the current lyric line on the car screen. Choose whether it shows on the title line, the artist line, or not at all.",
        "Fluid colours behind the header" to "Puts the song's colours behind the clock and title, and fades the full-screen cover into them.",
        "Voice control mic" to "Adds a mic button to Now Playing. Say pause, next, like, lyrics, search, or ask for a mood or genre to play. Hold the mic for the wake word if you've set it up.",
        "Review flag button" to "A flag in the header to mark a song with a wrong cover, bad audio or wrong tags so you can look at them later. It's also in every song's menu.",
        "Tap a song to read its lyrics" to "Tapping a library song opens full-screen lyrics instead of playing it, which also works offline for downloads. Long-press and View lyrics works either way.",
    )
}
