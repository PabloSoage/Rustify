# Themes

A theme is three colours: the accent, the background and the cards. Rustify makes every other tone from them.

```json
{"name": "Harbour", "author": "you", "accent": "#5CC8FF", "background": "#0D1620", "card": "#16232F"}
```

**Make one:** Settings, Appearance, *Save as a file*. Change the colours, then *Open a file* to see it.

**Share it:** add its line to [`themes.json`](themes.json) in a pull request. It appears under *Themes by others*.

The text of the app is always light, so the background and the cards have to be dark, and the accent has to stand out on both. A
theme that could not be read is refused by the app and by the tests: white on the background and on the card at 7:1, the accent on
both at 3:1, and `#121212` on the accent at 4:1.
