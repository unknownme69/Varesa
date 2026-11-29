# VARESA - MASTER PROJECT SPECIFICATION

## 1. Product Identity

Varesa is an anime-first Android media discovery application.

Core content proportions:
- 95% Anime.
- 5% Genshin Impact.
- Within the anime portion, 10% AI-generated.
- The remaining 90% of anime content must come from external sources.

AI-generated content must never exceed 10% of anime content.

Varesa must remain focused exclusively on anime and Genshin content.

## 2. Content Sources

Anime sources may include:
- YouTube.
- Kitsu.
- AniList.
- Jikan.
- Wikimedia Commons.
- Other legitimate, accessible media sources.

YouTube search query MUST be exactly:
anime

Do not append genres, character names, Genshin or other terms.

Additional video providers may be integrated when legally and technically supported.

Genshin content may include:
- Official HoYoverse artwork and promotional material.
- Character illustrations and fan art.
- Gameplay clips.
- Wallpapers and screenshots.

Preserve source attribution and creator information.

Do not scrape or redistribute copyrighted media without appropriate permission.

## 3. Discovery

Required features:
- Smart recommendations based on viewing behaviour.
- Trending and popular anime content.
- Character-based discovery.
- Surprise discovery.
- Genre filtering.
- Recently viewed history.
- Duplicate detection.
- Creator and source attribution.

Recommendations must remain within anime and Genshin.

## 4. Gallery

Required features:
- Full-screen image viewer.
- Pinch-to-zoom.
- Custom collections and folders.
- Favourites.
- Image downloads for offline viewing.
- Creator and source attribution.
- Duplicate detection.
- High-resolution artwork where available.

## 5. Videos

Required features:
- YouTube playback where supported.
- Video queue.
- Video favourites.
- Video thumbnails.
- Original source links.
- Additional legal video sources where available.

## 6. Widget System

The widget system requires a substantial redesign.

Requirements:
- True 2x2 minimum widget size.
- Resizing to larger dimensions.
- Adaptive layouts for different widget dimensions.
- No unnecessary visible text.
- Artwork and video thumbnails.
- Automatic online discovery.
- Saved collection mode.
- Mixed automatic and saved mode.
- Multiple widgets with independent feeds.
- Automatic content shuffle.
- Tap artwork to open its full item or original source.
- Refresh and pause controls.
- Adjustable refresh intervals.
- Default refresh interval: 30 minutes.

The widget must not depend exclusively on saved collections.

The widget must not require a permanent background service.

## 7. Personalisation and Appearance

Required features:
- Android system dynamic colours where supported.
- Wallpaper-derived colours.
- Light and dark themes.
- Manual accent-colour selection.
- Smooth transitions and subtle animations.
- Customisable application home-screen layout.
- Filters for AI artwork, fan art and other content types.

The application should feel native on Samsung One UI.

## 8. App Icon

The application icon must feature Varesa's face from Genshin Impact.

The user selected a particular round character portrait in the preceding conversation.

Do not silently substitute another portrait.

Before implementing the icon, locate or reconfirm the selected portrait and prepare it for Android adaptive icon shapes.

## 9. Performance and Background Behaviour

Varesa must be resource-conscious.

Requirements:
- Avoid excessive battery consumption.
- Avoid excessive background data usage.
- Avoid unnecessary memory consumption.
- Cache previously retrieved media.
- Deduplicate network requests.
- Limit concurrent downloads.
- Perform recommendation calculations locally where practical.
- Avoid permanent background services.

Background behaviour:
- Pause scheduled discovery when the screen is off.
- Suspend nonessential work during demanding foreground activity when reliably detectable.
- Respect Android Battery Saver.
- Reduce activity when battery is low.
- Suspend nonessential activity when the device is overheating.
- Respect network availability.
- Use Android WorkManager or appropriate scheduled work with constraints.
- Resume conservatively when conditions permit.
- Restore scheduling after device reboot.

Android cannot reliably identify every demanding foreground task on every device. Use supported signals and conservative fallback behaviour.

## 10. Cache, Notifications and Backup

Required features:
- Configurable cache size.
- Automatic cache cleanup.
- Offline access to downloaded media.
- Optional notifications for fresh discoveries.
- Backup and restore of saved collections.

## 11. Existing Bugs - Must Fix

The user tested the first successful APK and reported:

1. Only one widget size was available, and it was not 2x2.
2. The widget displayed text.
3. The widget displayed saved collection media instead of automatically discovering online content.
4. Content selection produced the error:
   "limit exceeds 20 maximum page size of 20".
5. The same error affected every toggle and prevented content from being viewed.

Fix the shared API pagination and request handling.
Respect each provider's maximum page size.
Implement pagination correctly.
Audit all screens, toggles and content providers.

## 12. Development Phases

Work in phases. Do not attempt an enormous unvalidated rewrite.

Phase 1: Repair the foundation.
- Fix pagination.
- Fix content loading.
- Repair source integrations.
- Repair broken toggles.
- Test all existing screens.

Phase 2: Restore core experience.
- Anime-first discovery.
- Correct anime/Genshin proportions.
- Gallery and video feeds.
- Automatic widget discovery.
- Correct widget sizing and appearance.

Phase 3: Intelligence.
- Smart recommendations.
- Trending content.
- Character discovery.
- Duplicate detection.

Phase 4: Appearance and personalisation.
- System dynamic colours.
- Manual themes.
- Varesa app icon.
- Layout customisation.
- Animations.

Phase 5: Performance.
- Battery-aware background scheduling.
- Cache management.
- Offline downloads.
- Notifications.
- Backup and restore.

Phase 6: Full testing.
- Build using GitHub Actions.
- Test on the user's Samsung Galaxy A37 5G.
- Test widgets at multiple sizes.
- Test offline behaviour.
- Test background restrictions.
- Test battery and memory usage.
- Verify every screen and toggle.

## 13. Development Environment

Repository:
https://github.com/unknownme69/Varesa

Local project:
~/projects/Varesa

Main branch:
main

Development environment:
- HP Chromebook x360 11 G2 EE.
- ChromeOS Linux environment.
- Debian 13.
- Codex CLI.
- GitHub Actions for Android builds.

The user is a beginner with computer development and prefers:
- Bundled instructions.
- Exact terminal commands.
- Minimal unnecessary back-and-forth.
- Complete and usable implementations.
- Clear explanations of where commands should be entered.

Local Java and Gradle are not installed. Use GitHub Actions for cloud builds.

## 14. Important Development Rules

- Preserve existing working functionality.
- Do not remove features to make compilation easier.
- Inspect existing implementation before changing it.
- Work in the defined phases.
- Validate changes before committing.
- Run git diff --check.
- Review the final diff for unrelated changes.
- Build and test using GitHub Actions.
- Do not claim a feature works until it has been tested.
- Keep this specification updated as project requirements evolve.

## Final Goal

Build a polished, lightweight, anime-first Android discovery application with Genshin content, intelligent recommendations, beautiful widgets, excellent media presentation and careful resource management.

Varesa should feel alive without draining the user's phone.
