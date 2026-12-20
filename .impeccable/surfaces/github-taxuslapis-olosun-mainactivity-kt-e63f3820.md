---
version: 1
slug: "github-taxuslapis-olosun-mainactivity-kt-e63f3820"
primary_target: "app/src/main/java/io/github/taxuslapis/olosun/MainActivity.kt"
related_targets: []
---

# Main DAW screen

Mode: Operate. Native Android (Compose), landscape tablet, finger only. German and English.
Job: lay notes into clips, clips onto a timeline, mix, keep the project.
Layout: transport bar; timeline with track heads; lower area switching piano roll / mixer, divider draggable.
Gestures: double-tap empty timeline = new clip; tap clip = open; drag = move; long press = duplicate/delete.
Piano roll: tap empty = note (1/16 grid); tap note = delete; drag note/right end = move/resize; drag velocity lane; two fingers scroll/zoom.
Mixer: volume, pan, mute, solo per track, master. Autosave with a project list.
Theme: always dark (user decision 2026-12-20; white was too bright, system setting ignored).
Step 2 limit: melodic tracks use the test synth; drum tracks are silent until step 3.

## Direction contract

THESIS: the song reads like a score of electronic music; refuses the grey-panel DAW with boxed clips.
OWN-WORLD: near-black neutral ground #26282B, bars #1D1F22, ink #E8E8E8, playhead #FF6A55; track colours #7FA7C4 #FF6A55 #4CC79A #F0BB3A as translucent score blocks with a solid top edge; square corners (2dp); no shadows, no gradients.
STORY: the user sees the whole song as colour fields, opens one, writes notes, and reads their strength as envelope wedges underneath.
FIRST VIEWPORT: 64dp transport bar; timeline above (ruler, 80dp tracks); piano roll below with 48dp rows, in-key rows lighter, velocity wedges under the grid; play button is the one inverted light control.
FORM: electronic study score; grounded candidate 1 of 7, picked by the user over the rolled candidate 4; seed:b4265379076df97c
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance
