# Flow icon sizing

Figma source: https://www.figma.com/design/7lgFDv2B6wuVuf3su2vZEs/?node-id=23-1794

The master artwork uses a stable 24×24 coordinate canvas; displayed component
sizes are semantic roles. The approved larger menu remains 26 dp. Stroke/padding
are part of the vector and are not recomputed at runtime.

| Role | Layout size | Use |
| --- | --- | --- |
| Default | 26 dp | Ordinary actions |
| Navigation | 26 dp | Bottom tabs |
| ProfileAction | 26 dp | New post / edit profile |
| Compact | 22 dp | Dense ordinary controls |
| TopBar | 22 dp | Search / share / settings |
| Status | 18 dp | Inline reactions / presence |
| Delivery | 14 dp | Sending / sent / read / delivery failure |
| ContextMenu | 22 dp | Common message menu slot and ordinary glyphs |
| PreviewDismiss | 18 dp | Close glyph inside a 24 dp thumbnail button |
| TouchTarget | 48 dp | Ordinary minimum interaction area, not artwork |

The bottom navigation panel is 80 dp high; system-navigation insets are outside it.

The plus inside a topbar button has a 2 dp inset on each side. This is an optical
exception for its dense, filled strokes. Ordinary close uses the Default canvas;
thumbnail close has a smaller semantic role. Square artwork is never squeezed
into a 13×8 or 14×17 layout rectangle.

Share uses a 1.6-unit stroked vector, edit uses 1.8 on the canonical 24-unit grid.
The context menu has dedicated assets with 2-unit strokes and rounded joins; the
pin silhouettes retain the same 22 dp size and have a 0.35-unit contour reinforcement.
These weights scale with the chosen role. They are intentionally independent of
the icon's outer dimensions. Logos, illustrations, bubble tails, app launch
artwork, animated vectors and oversized empty-state decoration are outside the
ordinary icon contract.

`FlowIconSize.kt` in common UIKit is generated from
`scripts/asset_board/icon-system.json`. Run
`python3 scripts/asset_board/sync_icon_sizes.py --check` from the outer repo to
detect drift. The manifest records the corresponding Figma variables/components.

The Figma plugin exports a temporary uniformly scaled copy at the source's logical
size. Its 48 px editor preview does not become the application's canvas. Version
2 imports preserve legacy pages and reject outer-frame aspect-ratio changes.

Android and iOS use the same Compose sizing. Build/install the app after edits;
refreshing the board or committing Git does not update an installed application.

Verification: Android APK assembly and common UIKit/shared compilation for the
iOS simulator. Real Android screenshots cover feed/chats/profile/direct chat.
Physical devices and a full iOS runtime visual pass remain separate checks.
