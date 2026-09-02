# Google Play store assets

Ready-to-upload assets for Camera Video Converter live in this directory.

| Asset | File | Upload notes |
| --- | --- | --- |
| App icon | `app-icon-512.png` | 512 x 512, 32-bit PNG |
| Feature graphic | `feature-graphic-1024x500.png` | 1024 x 500, opaque PNG |
| Phone screenshots | `phone/` | Portrait 24-bit PNG, 1080 x 2109 |

## Suggested accessibility text

- App icon: `Teal video camera with a white play symbol on a navy background.`
- Feature graphic: `A professional mirrorless camera and SD card with a luminous cyan-teal stream of video frames flowing into a smartphone with playback and share controls on a dark navy background.`
- `01-ready-to-convert.png`: `An HEVC camera clip ready for private offline conversion with its video metadata and 1080p output preset.`
- `02-completed.png`: `A completed offline conversion saved to Movies, with Share and Open actions.`
- `03-empty-state.png`: `The app's start screen inviting the user to choose H.264 or H.265 camera videos.`
- `04-about-privacy.png`: `The About dialog explaining offline processing, no internet permission, licensing, and the privacy-policy link.`

Upload the phone screenshots in their numbered order. The first two show the core conversion flow;
the remaining two explain clip selection and privacy.

The editable store-icon source is in `source/app-icon.svg`. The generated feature artwork is
retained in `source/` so the final crop can be reproduced.

The feature artwork was generated using this prompt: Google Play store feature banner for video
converter app. High-end modern 3D illustration. Clean unbranded pro mirrorless camera with premium
cinema lens on the left, an SD card beside it. A luminous fluid stream of glowing cyan-teal (#2CB1BC)
data particles and video frames flows gracefully into a modern sleek smartphone on the right. The
smartphone display shows a crisp video playing with an elegant teal play and share button. Deep
dark navy blue background (#102A43), moody cinematic studio rim lighting, ultra-clean, minimal,
premium commercial tech aesthetic, no brand names, no logos, no text, 8k resolution. The final
image is a centered 1024x500 crop of that source.

The screenshots were captured from the real app running on a Samsung Galaxy S25 Ultra. System bars
and the phone's edge-panel handle were removed; the app UI itself was not altered.
