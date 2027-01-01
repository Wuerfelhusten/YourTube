# Changelog

Every release needs a section `## <version>` here (the release workflow fails without one).
The section becomes the GitHub release text and is shown in the app after the update.

## 0.4.3

Fixes.

- GIFs now also show in the comments of Shorts and in replies to comments; there they were still missing

## 0.4.2

Fixes.

- Less battery use while the app is open: YouTube's loading spinner at the end of every list kept turning far below the screen and made the app redraw all the time; it now pauses until you scroll to it

## 0.4.1

Fixes.

- Much less battery and data use in the background: with the screen off or another app open, the picture drops to the lowest quality after 15 seconds (the sound stays the same) and returns when you come back
- A paused video no longer keeps the app busy in the background

## 0.4.0

New.

- Signed in, the "You" tab shows your profile picture (of the active channel) like the official app
- The "YouTube" top bar brand uses YouTube's own wordmark instead of a plain bold font, like on the website

## 0.3.2

Fixes.

- Shorts start with sound, also when the Shorts tab is opened before the page has finished loading; muting a Short yourself is kept
- The Shorts progress bar can be dragged while the Short plays, not only when it is paused

## 0.3.1

New.

- GIFs in comments are shown: m.youtube only displays "GIFs aren't supported on this device", YourTube now loads the GIF and shows it in place

## 0.3.0

New.

- Free films (YouTube Movies "free with ads") now play: m.youtube refuses them in mobile browsers, so YourTube plays them through YouTube's desktop player in the background - inside the normal watch page, with its own controls, fullscreen, mini player and media controls

## 0.2.9

Fixes.

- The app no longer becomes extremely slow and drops out when notifications were denied: it asked for the permission again in an endless loop. It now asks at most once per start

## 0.2.8

Fixes.

- A paused Short stays paused when you open or close the comments; tapping the video plays it again

## 0.2.7

New.

- Crash report: Settings > About > Crash report. Records crashes, freezes and the app being closed by Android, and shares them as a text file (with device, Android and WebView version). Nothing is sent automatically

Fixes.

- The app no longer closes on the next touch after the page engine (WebView) crashed in the background

## 0.2.6

Fixes.

- The app now looks for updates every time it is opened (at most every 4 hours), not only after it was force-closed

## 0.2.5

New.

- Minimum quality for "Auto", separately for Wi-Fi (default 720p) and mobile data (default off): videos no longer start at 240p/360p. The upper end follows the screen resolution
- Quality menu in the player shows the levels the video really has, up to 1440p and 4K
- Pinch to zoom in fullscreen: fill the screen (crops the edges) or show the whole video

Fixes.

- The video no longer ends up shifted or cut off after rotating into fullscreen
- No SponsorBlock strip at the bottom edge in fullscreen; segments show on the seekbar when the controls are open

## 0.2.4

Fixes.

- The video thumbnail shows while a video loads instead of a grey box with a pixelated play icon
- The SponsorBlock "skip" prompt no longer sticks around when switching to another video

## 0.2.3

Fixes.

- SponsorBlock strip, skip and tools buttons sit on the video again on wide screens (unfolded foldables, tablets) instead of below it
- Only the real Google sign-in pages stay in the app; look-alike addresses open in the browser
- Login cookies are no longer included in Android cloud backups or device transfers

## 0.2.1

Fullscreen gestures and more branding options.

- Brightness and volume only react at the outer left and right edges, no longer in the middle or over the seekbar
- New setting: Playback > Brightness and volume by swiping (on by default)
- Gestures pause while a menu is open (YouTube quality / speed menu, comments, YourTube tools)
- Back closes an open YouTube menu or the comments first instead of leaving fullscreen or minimizing the player
- Branding: two more top bar options, "YouTube logo and name" and "YouTube logo and Premium"
- App icon: new "YouTube" variant (red play button on white)

## 0.2.0

Notifications.

- Bell in the top bar with the number of unread YouTube notifications; opens the notification inbox (replies, mentions, channels with the bell on) as a native screen
- Android notifications for new YouTube notifications, checked in the background
- Optional notifications for every new video from your subscriptions (off by default)
- Replies and comment notifications open the comments and jump to the comment (replies are expanded)
- Settings > Notifications: check interval, only on Wi-Fi, check now
- "What is new" after every update and a changelog under Settings > About
- Fixed: the related-videos chips on the watch page floated below the player
- Fixed: opening a notification or shared link while the settings were open
- Fixed: vnd.youtube links from other apps, channel links shared as /%40handle

## 0.1.0

First release.

- YouTube without ads, using Brave's adblock engine and cookie-banner blocking
- Native app shell modelled on the YouTube app: tabs, search, mini player, fullscreen
- Background playback, picture-in-picture and media notification
- SponsorBlock with a mode per category (skip, skip button, mark only, ignore)
- Return YouTube Dislike, DeArrow titles, original audio instead of AI dubbing
- Feed filters: Shorts, posts, mixes, watched videos, minimum length, keywords
- Own branding in the top bar and six app icons to choose from
- Updates itself from GitHub releases
