# tonearm

tonearm is a small Kotlin library that searches YouTube, SoundCloud, Bandcamp, Audius and Free Music Archive and gives you direct links to the audio. You don't need an account or an API key. It runs on Android and on Java 11 or newer, and it was made for [Aurora](https://github.com/nessli420/aurora), a music player.

| Source | Audio | Requests to get a link |
|---|---|---|
| YouTube and YouTube Music | Opus or AAC, about 130 to 160 kbps | 1 |
| SoundCloud | AAC, up to 160 kbps | 1 after a search, otherwise 2 |
| Bandcamp | MP3, 128 kbps | 1 |
| Audius | MP3, 320 kbps | None after a search, otherwise 1 |
| Free Music Archive | MP3 | None |

YouTube and SoundCloud also want an anonymous ID with each lookup, so the first one takes at least one extra request. To keep those IDs when your app restarts, implement the small `Memory` interface and pass it to `Tonearm`.

## Install

Add JitPack and the library to your Gradle build:

```kotlin
repositories { maven("https://jitpack.io") }
dependencies { implementation("com.github.nessli420:tonearm:0.3.0") }
```

## Find and play a song

```kotlin
val tonearm = Tonearm(okHttpClient)

// search every source at once
val results = tonearm.search("around the world")
val track = results.tracks[SourceId.YOUTUBE]?.firstOrNull() ?: return

// get its links, best quality first
val best = tonearm.streams(track).audio.first()
println("${best.codec}, ${best.kbps} kbps: ${best.url}")

// or start from a link someone pasted
val linked = tonearm.track("https://soundcloud.com/forss/flickermood")
```

All calls block, so run them on a background thread.

Most SoundCloud songs and all YouTube live streams come as HLS playlists, which your player has to support. `best.delivery` tells you whether you have a playlist or a file. Links can also expire. `best.expiresAt` is the time that happens, or null if the source doesn't say.

YouTube results include video links too, without sound, in `streams(track).video`.

## Handle errors

`search` doesn't fail when one source does. You get what the others found, and the error is in `results.failures`. A source that takes longer than six seconds counts as failed, which you can change with `timeoutMs`.

The other calls throw a `LookupException` when a source answers but won't give you the song. Its `reason` says why, for example `GONE`, `SIGN_IN` or `PROTECTED`. If the source can't be reached, you get a normal `IOException`.

If a link stops working while a song plays, call `tonearm.refused(track.source, track.id)` and then `streams` again for a fresh one. To check a link before you play it, use `tonearm.opens(best)`.

## More from YouTube

`search` only returns songs. The `YouTube` class can also find ordinary videos and read comments and descriptions:

```kotlin
val youtube = YouTube(okHttpClient)

youtube.videos("around the world official video")
youtube.details(track.id)   // description, date and cover

val page = youtube.comments(track.id)   // null if comments are turned off
page?.next?.let { youtube.comments(track.id, it) }
```

## Use a SoundCloud account

If someone is signed in to SoundCloud in your app, you can pass their OAuth token. tonearm then also finds the full version of songs that need their subscription.

```kotlin
val soundcloud = SoundCloud(okHttpClient, account = { token })   // null for a guest
val tonearm = Tonearm(okHttpClient, listOf(YouTube(okHttpClient), soundcloud))
```

The token only goes to SoundCloud's API and is never stored. So far this has only been tested with mock responses, not with a real subscription.

## What it can't do

- Play encrypted songs. SoundCloud gives out some of its songs only that way.
- Get the full version of a song that needs a subscription you don't have.
- Open YouTube videos that need an account, such as age-restricted ones.
- Read playlists or sign anyone in.

Of the five sources, only Audius has a public API for this. The others can change without notice, and lookups may then fail with `UNREADABLE` or `REFUSED` until tonearm is updated. `REFUSED` can also mean you sent too many requests in a short time.

What you may play or download depends on each source's terms and the law where you live.

## Build and test

```
./gradlew build
```

The tests use mock responses. To try the real sources and see how long each step takes, run:

```
TONEARM_LIVE=1 ./gradlew test --tests '*LiveTest'
```

## License

[Apache License 2.0](LICENSE)
