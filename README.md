# tonearm

A small Kotlin library that finds songs on several music sources and gives plain links to their audio, with as few requests as each source allows. It runs on Android and any JVM from Java 11, needs no account or key, and is licensed under Apache 2.0.

| Source | Audio | Requests for a song's link |
|---|---|---|
| YouTube and YouTube Music | Opus or AAC, about 130-160 kbps, and video without sound; live streams as HLS | 1 |
| SoundCloud | AAC, 160 kbps, as an HLS playlist | 1 after a search, otherwise 2 |
| Bandcamp | MP3, 128 kbps | 1 |
| Audius | MP3, 320 kbps | 0 after a search, otherwise 1 |
| Free Music Archive | MP3 | 0 |

The first lookup on YouTube and SoundCloud takes one more, for the anonymous id both hand out. A `Memory` keeps those ids over a restart.

## Use

```kotlin
val tonearm = Tonearm(okHttpClient)

// every source at the same time; one that fails or is slow doesn't hold up the others
val results = tonearm.search("around the world")
val song = results.tracks[SourceId.YOUTUBE]?.firstOrNull()

// or from an address
val linked = tonearm.track("https://soundcloud.com/forss/flickermood")

val best = tonearm.streams(linked!!).audio.first()
println("${best.codec} ${best.kbps} kbps ${best.delivery}: ${best.url}")
```

Calls block, so make them from a background thread. They throw a `LookupException` with a `Reason` when a source won't give a song, such as `GONE`, `SIGN_IN` or `PROTECTED`, and another `IOException` when it can't be reached.

Each source also works alone: `SoundCloud(okHttpClient).search("...")`. `YouTube` can do more than the others:

```kotlin
val youtube = YouTube(okHttpClient)
youtube.videos("around the world official video")   // what search leaves out: uploads that aren't songs
youtube.comments(videoId, language = "de")          // page by page, null when they are turned off
youtube.details(videoId)                            // description, date and the largest picture
```

`SoundCloud` can ask as someone who signed in, and then gets the songs their subscription plays in full. Give it their oauth token, or null for a guest:

```kotlin
val soundcloud = SoundCloud(okHttpClient, account = { signedInToken })
```

The token is only sent to SoundCloud's own api and never kept. Pass your own list of sources to `Tonearm` to use it there.

If a link is turned away while playing, call `tonearm.refused(source, id)` and look the song up again. `tonearm.opens(stream)` tells beforehand whether a link plays.

## What it leaves out

- Songs that are only given out encrypted, which on SoundCloud are many of the major labels', and songs behind a subscription the account doesn't have. It never works around either.
- YouTube videos that need an account, such as those with an age limit. The YouTube clients that take a sign-in only give links that its player script has to unlock.
- Playlists, and signing in: getting an account's token is up to the app.

Apart from Audius, the sources have no public api for this. They can change at any time, and a lookup then fails with `UNREADABLE` or `REFUSED` until the library is updated. Whether you may play or keep a song is up to its source's terms and your local law.

## Add it to a project

It is built by [JitPack](https://jitpack.io/#nessli420/tonearm):

```kotlin
repositories { maven("https://jitpack.io") }
dependencies { implementation("com.github.nessli420:tonearm:0.2.0") }
```

## Build

```
./gradlew build
```

The tests use made-up answers. To ask the real sources and see how long each step takes:

```
TONEARM_LIVE=1 ./gradlew test --tests '*LiveTest'
```

## License

[Apache License 2.0](LICENSE)
