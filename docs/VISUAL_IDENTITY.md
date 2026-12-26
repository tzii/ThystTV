# ThystTV Visual Identity

## Positioning

ThystTV should feel like a polished, open-source Android viewer app: dark, fast, clean, technical, and viewer-first.

Avoid copying Twitch branding. The app can reference streaming/player UX, but it should have its own visual identity.

## Core Look

- Charcoal dark surfaces with soft cyan accents
- Gem app mark with cyan play icon
- Self-hosted Outfit typography
- Plain, straight device frames without decorative stickers or tilt
- Real screenshots preferred over fake UI
- Plain, literal copy without marketing slogans
- GitHub/open-source friendly presentation
- Not gamer-cringe
- Not neon overload
- Not a Twitch clone

## Hero / Banner Direction

Good directions:

- plain, literal headline paired with one large, straight real player screenshot
- floating chat visibly working over real stream footage
- primary APK download action with compatibility, Obtainium, and SHA-256 verification easy to reach
- real floating chat recording and current release highlights (floating chat, live rewind with synced chat, Drops)
- subtle charcoal/cyan hierarchy without decorative stickers, dotted grids, or angled motion

Avoid:

- Twitch logo or Twitch wordmark
- marketing slogans, all-caps eyebrow labels, or zero-padded numbering (`01`–`04`)
- floating stickers, angled phone mockups, hover tilt, or looping decorative animation
- random streamer faces unless from safe screenshots
- fake impossible UI
- messy collage
- unreadable tiny screenshots
- generic AI-app gradients or excessive glow

## Screenshot Rules

- Prefer real screenshots.
- Keep feature popups readable and straight.
- Do not crop away important UI state.
- Do not show private account data.
- Avoid notches unless the target device actually has one.
- Use screenshots that demonstrate real features:
  - floating chat (appearance menu, Clear/Shade/Solid)
  - playback speed and quality selection
  - local stats
  - large-screen and wide Settings behavior

## Recent Visual Lessons

- Launcher icon backgrounds need enough contrast so the purple mark does not blend into the background.
- Player menus should follow one coherent Material direction: clean chips, theme-aware sheets, no awkward shadows or nested scrollbars.
- Updater/changelog content needs rendered Markdown, not raw Markdown text.
- Stats range controls must avoid clipped text and stray divider lines.
- Floating chat is a video overlay, so it should prioritize readability over matching the light app surface.
- The floating chat card may sit on letterbox bars in Fit, which is intended. For README/site captures, switch the player to Fill so the card sits over the picture, then restore the viewer's display mode.
- Pick footage without streamer faces (animal cams work), and turn off third-party emotes for the capture if they show faces.

## README/Site Rules

The website uses a restrained editorial layout with charcoal surfaces, a cyan
accent, self-hosted Outfit typography, and the gem icon. The hero leads with a
literal summary and one large, straight real player screenshot; no dotted grid,
orbit lines, angled stickers, hover tilt, or continuous decorative animation
compete with the footage. A direct demonstration section embeds the real
floating-chat recording alongside concise highlights of the current release
(floating chat, live rewind with synced chat, and Drops). Four selectable
feature tabs use literal labels (no `01`–`04` prefixes) and persist the active
tab in the URL. Installation requirements, Obtainium, APK SHA-256 verification,
and a direct link to the Windows sibling app sit beside Download. Dark is the
initial theme, with a light theme toggle, accessible keyboard focus,
`prefers-reduced-motion` support, Xtra attribution, and a subtle linked
"Made by tzii" credit in the footer.

Reuse public device screenshots and native layout previews unchanged. Label
recording builds, pre-1.3 footage, and sample-data previews clearly, and keep
links to full-size control images. Keep the GitHub Pages static architecture and
make download, verification, video playback, project resources, and all four
feature panels usable without JavaScript. Typeface licensing lives in
`docs/fonts/OFL-Outfit.txt`.

- Screenshots should support the narrative.
- Do not duplicate the same navigation concepts in multiple places.
- Docs and Contribute should serve different purposes.
- Use concise, literal captions without separator dots.
- Prefer one clear, straight hero screenshot over decorative collages.

## Asset Safety

Never commit:

- private screenshots
- account tokens
- personal notifications
- unreleased private APK links
- third-party logos used in a misleading way
