# Original Lorevelin visual design

The first published reader (`8f372f4`) used a WebView. The design has been translated to the native Jetpack Compose interface without reintroducing a browser or changing the playback, import, export or storage architecture.

| Token | Light | Dark |
| --- | --- | --- |
| Background | `#f4f7f6` | `#101e26` |
| Surface | `#ffffff` | `#182c36` |
| Text | `#142b36` | `#e5f4f0` |
| Muted text | `#597079` | `#abc1c3` |
| Border | `#d7e3df` | `#34515b` |
| Primary | `#116e57` | `#74e0bd` |
| Soft accent | `#e0f0ea` | `#23463e` |
| Danger | `#a12c3c` | `#ffacb6` |

`LorevelinTheme.kt` maps the original colors, typography and shape tokens to Material 3. `ReaderPanels.kt` recreates the branded header, library filters and bordered cards, listening panel and footer. The player panel stays visible while text scrolls on sufficiently tall displays; compact displays and large font settings use normal scrolling. The visible reader window is bounded to 100 speech segments and grouped into paragraphs with individually clickable sentence spans. The controls remain native, including voice selection, estimated listening time, WAV export, deletion and system media controls.

The settings activity uses the same palette, branded fixed header and shared bordered cards. Inline pause chips, language badges, separate reader-menu switches and expandable radio-button voice lists make the difference between selecting a default voice and auditioning it explicit. The entire body scrolls while Done remains accessible. The installed Android suite captures both settings views and checks persistence.

See [architecture](ARCHITECTURE.md) and [development](DEVELOPMENT.md).
