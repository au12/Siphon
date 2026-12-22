# Themes

Every theme is free. Siphon has seven built in (Forest, Marquee, Daylight, Ink, Harbor, Midnight and Paper), an accent colour you can change on any of them, and a theme of your own.

## Making your own

Settings › Look › **Make your own theme**. Pick four colours:

| You pick | Siphon works out |
|---|---|
| Background | Whether the theme is light or dark |
| Cards | Two deeper card shades and the lines between things |
| Text | Secondary and faint text, mixed toward the background |
| Accent | A light and a deep shade for buttons and bars, and the text colour on buttons (dark or white, whichever is easier to read) |

The preview shows the result as you go. If a pair of colours would be hard to read, the editor says which (it checks the WCAG contrast ratio: at least 4.5 for text, 3 for faint text and the accent). It's a warning, not a rule: you can still use the theme.

## Sharing

**Share this theme** gives a link like `siphon://theme/eyJzaXBob25UaGV…`. Opening it on a device with Siphon shows the theme with a **Use** button; nothing changes until you tap it. The editor also shows the link as a QR code, which the camera on another phone can scan.

You can also paste a link, or the theme file's text, into Settings › Look › **Add a shared theme** (and on Apple devices open a `.json` theme file).

## The theme file

A theme is a small JSON file:

```json
{"siphonTheme":1,"name":"Harbor at night","colors":{"bg":"#0A121C","surface":"#0F1A27","surface2":"#18232F","surface3":"#212B38","line":"#2E3844","text":"#EAF1F7","text2":"#A7AEB5","text3":"#8C939B","accent":"#5FB3C9","accentLight":"#A7D5E1","accentDeep":"#3E7483","onAccent":"#15120A","danger":"#E8735F","success":"#8FC79A"}}
```

Only `siphonTheme` (always `1`), `bg`, `surface`, `text` and `accent` are required; Siphon works out any colour that's missing, and whether the theme is light from the background. Colours are `#RRGGBB`. The name is cleaned up (control characters removed, at most 40 characters) and becomes "Custom" if empty. The link is the same JSON, Base64url-encoded without padding, after `siphon://theme/`.

The rules are written once in [`spec/reference.py`](../spec/reference.py) and checked by the same test cases on every platform, so a theme looks the same on an iPhone, a Mac and an Android phone.
