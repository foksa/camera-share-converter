# Google Play store assets

Ready-to-upload assets for Camera Video Converter live in this directory.

| Asset | File | Upload notes |
| --- | --- | --- |
| App icon | `app-icon-512.png` | 512 x 512, 32-bit PNG |
| Feature graphic | `feature-graphic-1024x500.png` | 1024 x 500, opaque PNG |
| Phone screenshots | `phone/` | Portrait 24-bit PNG, 1080 x 2109 |

## Suggested accessibility text

- App icon: `Teal video camera with a white play symbol on a navy background.`
- Feature graphic: `Camera footage becoming a clean, shareable video file through an offline conversion path.`
- `01-ready-to-convert.png`: `An HEVC camera clip ready for private offline conversion with its video metadata and 1080p output preset.`
- `02-completed.png`: `A completed offline conversion saved to Movies, with Share and Open actions.`
- `03-empty-state.png`: `The app's start screen inviting the user to choose H.264 or H.265 camera videos.`
- `04-about-privacy.png`: `The About dialog explaining offline processing, no internet permission, licensing, and the privacy-policy link.`

Upload the phone screenshots in their numbered order. The first two show the core conversion flow;
the remaining two explain clip selection and privacy.

The editable store-icon source is in `source/app-icon.svg`. The generated feature artwork is
retained in `source/` so the final crop can be reproduced.

The feature artwork was generated with the built-in image-generation tool using this production
prompt: a minimal, wide visual of translucent camera-footage frames and codec-like fragments
flowing through a clean conversion path toward one shareable video file; premium vector-like 3D
style; deep navy, dark blue, teal, and white palette; no text, brands, devices, people, badges, or
watermarks. The final image is a centered crop of that source.

The screenshots were captured from the real app running on a Samsung Galaxy S25 Ultra. System bars
and the phone's edge-panel handle were removed; the app UI itself was not altered.
