---
name: Audiobook Canvas
description: Every project is a bound volume and every character is cast a colour.
colors:
  primary: "#2B6952"
  on-primary: "#FFFFFF"
  primary-container: "#B0F0D2"
  on-primary-container: "#0C513B"
  secondary-container: "#D2E8DB"
  on-secondary-container: "#384B42"
  tertiary: "#7C5800"
  tertiary-fixed-dim: "#F8BD49"
  on-tertiary-fixed: "#271900"
  tertiary-container: "#FFDEA8"
  error: "#BA1A1A"
  background: "#F7FAF6"
  on-surface: "#181D1A"
  on-surface-variant: "#3F4943"
  surface-container-lowest: "#FFFFFF"
  surface-container-low: "#F1F5F0"
  surface-container: "#EBEFEA"
  surface-container-high: "#E5E9E5"
  surface-container-highest: "#DFE4DF"
  outline: "#6F7A73"
  outline-variant: "#BEC9C2"
  cloth-green: "#205D46"
  cloth-oxblood: "#90323C"
  cloth-navy: "#325385"
  cloth-ochre: "#714B00"
  cloth-plum: "#694479"
  cloth-teal: "#015C63"
  cloth-rust: "#8A3A13"
  cloth-slate: "#49545F"
  cloth-gilt: "#FFDEA8"
  cloth-gilt-muted: "#D9C9A6"
  cast-0: "#98453C"
  cast-1: "#914C0D"
  cast-2: "#795900"
  cast-3: "#5D6300"
  cast-4: "#266B35"
  cast-5: "#006A60"
  cast-6: "#00677C"
  cast-7: "#2D5F9E"
  cast-8: "#62539E"
  cast-9: "#834886"
  status-idle: "#636D67"
  status-in-progress: "#006A60"
  status-processing: "#0F6FAF"
  status-review: "#896500"
  status-done: "#2A793C"
  status-error: "#BA1A1A"
typography:
  display:
    fontFamily: "sans-serif (Roboto)"
    fontSize: "32sp"
    fontWeight: 800
    lineHeight: "40sp"
    letterSpacing: "-0.02em"
  headline:
    fontFamily: "sans-serif (Roboto)"
    fontSize: "24sp"
    fontWeight: 700
    lineHeight: "32sp"
    letterSpacing: "-0.01em"
  cloth-title:
    fontFamily: "sans-serif (Roboto)"
    fontSize: "26sp"
    fontWeight: 800
    lineHeight: 1.05
    letterSpacing: "-0.01em"
  title:
    fontFamily: "sans-serif (Roboto)"
    fontSize: "22sp"
    fontWeight: 700
    lineHeight: "28sp"
  book-title:
    fontFamily: "sans-serif (Roboto)"
    fontSize: "19sp"
    fontWeight: 700
    letterSpacing: "-0.005em"
  title-medium:
    fontFamily: "sans-serif (Roboto)"
    fontSize: "16sp"
    fontWeight: 600
    lineHeight: "24sp"
  body:
    fontFamily: "sans-serif (Roboto)"
    fontSize: "16sp"
    fontWeight: 400
    lineHeight: 1.15
  body-muted:
    fontFamily: "sans-serif (Roboto)"
    fontSize: "14sp"
    fontWeight: 400
    lineHeight: 1.1
  label:
    fontFamily: "sans-serif (Roboto)"
    fontSize: "14sp"
    fontWeight: 600
    lineHeight: "20sp"
  section-label:
    fontFamily: "sans-serif (Roboto)"
    fontSize: "14sp"
    fontWeight: 700
    letterSpacing: "0.01em"
  caption:
    fontFamily: "sans-serif (Roboto)"
    fontSize: "12sp"
    fontWeight: 500
    lineHeight: "16sp"
rounded:
  progress: "4dp"
  chip: "10dp"
  spine: "10dp"
  small: "12dp"
  field: "16dp"
  medium: "20dp"
  card: "24dp"
  large: "28dp"
  extra-large: "32dp"
  pill: "50%"
spacing:
  xxs: "4dp"
  xs: "8dp"
  sm: "12dp"
  md: "16dp"
  lg: "24dp"
  xl: "32dp"
  xxl: "48dp"
  list-item-gap: "10dp"
  screen-margin: "16dp"
components:
  button-primary:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.on-primary}"
    typography: "{typography.label}"
    rounded: "{rounded.pill}"
    padding: "0 24dp"
    height: "52dp"
  button-tonal:
    backgroundColor: "{colors.secondary-container}"
    textColor: "{colors.on-secondary-container}"
    typography: "{typography.label}"
    rounded: "{rounded.pill}"
    height: "52dp"
  button-outlined:
    textColor: "{colors.primary}"
    typography: "{typography.label}"
    rounded: "{rounded.pill}"
    height: "52dp"
  fab-gilt:
    backgroundColor: "{colors.tertiary-fixed-dim}"
    textColor: "{colors.on-tertiary-fixed}"
    typography: "{typography.label}"
  card:
    backgroundColor: "{colors.surface-container-low}"
    rounded: "{rounded.card}"
    padding: "16dp"
  card-section:
    backgroundColor: "{colors.surface-container}"
    rounded: "{rounded.card}"
    padding: "8dp 16dp"
  card-book:
    backgroundColor: "{colors.surface-container-lowest}"
    rounded: "{rounded.large}"
    padding: "16dp 8dp 16dp 16dp"
  card-book-selected:
    backgroundColor: "{colors.secondary-container}"
  book-spine:
    backgroundColor: "{colors.cloth-green}"
    textColor: "{colors.cloth-gilt}"
    width: "56dp"
  cloth-header:
    backgroundColor: "{colors.cloth-green}"
    textColor: "{colors.cloth-gilt}"
    typography: "{typography.cloth-title}"
    rounded: "{rounded.extra-large}"
    padding: "24dp"
  text-field:
    textColor: "{colors.on-surface}"
    rounded: "{rounded.field}"
  chip:
    typography: "{typography.label}"
    rounded: "{rounded.chip}"
  status-pill:
    backgroundColor: "{colors.surface-container-highest}"
    textColor: "{colors.on-surface-variant}"
    typography: "{typography.label}"
    rounded: "{rounded.pill}"
    padding: "4dp 10dp"
  cast-avatar:
    backgroundColor: "{colors.cast-4}"
    textColor: "{colors.on-primary}"
    rounded: "{rounded.pill}"
    size: "44dp"
  player-play:
    backgroundColor: "{colors.tertiary-fixed-dim}"
    textColor: "{colors.on-tertiary-fixed}"
    rounded: "{rounded.pill}"
    size: "96dp"
---

# Design System: Audiobook Canvas

## Overview

**Creative North Star: "Bookcloth"**

The app is a library shelf of buckram-bound volumes. Every project gets one of eight dark cloth colours, picked from its project id, and keeps it on the shelf card's spine, on its setup screen's header, and on the player cover. Gilt lettering sits on every cloth. Every character in a book also gets a cast colour from a ten-hue harmonised palette, and that colour follows the character's lines through review. The narrator stays neutral. The ground under all of it is a cool grey-green in light mode and a deep green-black in dark mode, never cream.

Controls are standard Material 3 Expressive (MDC 1.14): pill buttons, wavy progress, and outlined text fields. The world supplies the palette, the heavy-weight type contrast, the generous corners, and two signature moves: the cloth spine and cloth header, and the cast colour. Density is comfortable and phone-first. Hierarchy comes from type-scale contrast and surface tone, not from shadow. Pipeline state shows as tinted pills that re-colour a row in place without moving it.

Light and dark share every token name. Only the scheme roles, cast colours and status colours change between themes. The cloths, gilt and Material Fixed roles are the same in both, because a spine is a physical object.

**Key Characteristics:**
- Bottle-green buckram primary, gilt tertiary, cool grey-green neutrals.
- Eight cloth colours, one per project, the same in light and dark.
- Ten cast colours, one per character, each with solid, container and on-container steps.
- A status vocabulary in six colours (idle, in progress, processing, review, done, error), each with an ink, a container and an on-container.
- Flat, tone-stepped surfaces with 0dp card elevation.
- Expressive corners: 24dp cards, 32dp cloth header, pill buttons and pills.
- Heavy headline weights (800 and 700) over regular body text.

## Colors

Cool, cloth-dark and gilt-lit: a green buckram scheme carries the chrome, and saturated colour is kept for identity (cloth, cast) and state.

All hex values in the frontmatter are the light (default) configuration. Dark equivalents of the scheme, cast and status roles live in `values-night/colors.xml` under the same names and are listed in the sidecar. Dynamic wallpaper colour is deliberately off.

### Primary
- **Bottle-Green Buckram** (primary): app bar actions, focused field strokes, section labels, selection checks, filled buttons, and the progress indicator. In dark mode it lifts to a pale jade.
- **Pale Jade Container** (primary-container): tonal emphasis on primary actions.

### Secondary
- **Quiet Cloth** (secondary-container): the same green at low chroma. It fills tonal buttons, progress tracks, and the background of a selected book card.

### Tertiary
- **Gilt Foil** (tertiary, tertiary-fixed-dim, on-tertiary-fixed): the one warm accent on a screen. It appears only on the extended "Import book" FAB, the FAB, and the player's play button, all on tertiary-fixed-dim, plus the empty-shelf illustration tint.

### Book Cloths
- **Green, Oxblood, Navy, Ochre, Plum, Teal, Rust, Slate** (cloth-*): spine and header fields. `BookCloth.forProject` picks one with `projectId mod 8`.
- **Gilt** (cloth-gilt) and **Muted Gilt** (cloth-gilt-muted): monograms, cloth titles, the two spine rules, and the meta line on a cloth field.

### Cast
- **Ten harmonised hues** (cast-0 to cast-9, chroma 44): avatar discs use the solid with `on_cast` text, and the speaker picker uses the container with on-container text. `CastColor` assigns distinct slots to the first ten names of the alphabetised roster and hashes any name after that. Voice and role chips also take their tints from these containers.

### Status
- **Idle, In Progress, Processing, Review, Done, Error** (status-*): the strong ink colours the dot inside a pill. A pale container fills the pill, and an on-container colour (at least 4.5:1) sets its text.

### Neutral
- **Cool Grey-Green Ground** (background): the screen ground and the app-bar and system-bar colour.
- **Surface Container ladder** (surface-container-lowest to surface-container-highest): depth by tone. Books use lowest in light mode and step up to container in dark mode, scenes use low, and form sections use container.
- **Ink** (on-surface) and **Muted Ink** (on-surface-variant): body text and meta, labels, and chevrons.
- **Outline** (outline) and **Outline Variant** (outline-variant): unfocused field strokes and hairlines.

### Named Rules
**The Physical Cloth Rule.** Cloth colours, gilt and the Fixed roles never change between light and dark. Only the scheme, cast and status roles flip.

**The Single Gilt Rule.** Each screen has at most one gilt-filled control: the import FAB on the shelf, or the play button in the player. Dialogs stay gilt-free.

**The Never-Cream Rule.** Neutrals are cool grey-green (chroma 5 to 9). Warmth comes only from gilt and cloth.

**The Cast-Follows-Character Rule.** A character wears the same cast colour on every surface that shows them, and the narrator stays neutral.

## Typography

**Display Font:** platform sans-serif (Roboto)
**Body Font:** platform sans-serif (Roboto)

**Character:** One family with Expressive weight contrast. Headlines are heavy (800 and 700) and slightly tightened, body text is regular with a little extra leading, and labels are semibold.

### Hierarchy
- **Display** (800, 32sp, -0.02em): the shelf title "Audiobook Projects", which sits under a blank top bar. Used as an accessibility heading.
- **Headline** (700, 24sp): screen-level headings.
- **Cloth Title** (800, 26sp, gilt): the book title on a cloth header or player cover. Monograms use the same gilt 800 weight at 24sp on the spine, 44sp on the header and 96sp on the cover.
- **Title** (700, 22sp): toolbar titles, empty-state titles, and the scene description heading.
- **Book Title** (700, 19sp, -0.005em): book titles on shelf cards, two lines at most.
- **Title Medium** (600, 16sp): scene numbers and row titles.
- **Body** (400, 16sp, line-height x1.15): book text and values. Review lines open the leading up to x1.3.
- **Body Muted** (400, 14sp, on-surface-variant): meta lines, the shelf summary, and info-row labels.
- **Label** (600, 14sp): buttons, chips and pills (pills set it at 12sp).
- **Section Label** (700, 14sp, primary, sentence case): the heading over a group of controls on a form screen ("Details", "Progress", "Source file").
- **Caption** (12sp, on-surface-variant, sentence case): scene atmosphere and POV notes.

### Named Rules
**The Sentence-Case Rule.** No all-caps anywhere. Section labels and captions explicitly turn off `textAllCaps`.

## Layout

Values are Android dp and sp. Spacing is a 4dp-based scale (4, 8, 12, 16, 24, 32, 48). Screen gutters are 16dp on compact widths and 24dp from 600dp width up. List cards sit 10dp apart. The shelf list leaves 104dp of bottom clearance so the last card stays clear of the FAB. Touch targets are at least 48dp, and buttons are 52dp tall.

Breakpoints always use width qualifiers (never `sw`), so an unfolded screen split to phone width falls back to compact. Compact is the default single column. Medium (from 600dp) shows card lists as a 2-column grid: 12dp list padding plus 12dp item margin gives a 24dp gutter and 24dp between columns. Expanded (from 840dp) splits into two panes with a fixed 340dp supporting pane. Form and reading columns cap at 640dp, and two-column screens cap at 1040dp. On wide screens the setup screen puts the form beside its progress and history cards.

Info rows put the label at its natural width and let the value fill the remaining space, aligned to the end and ellipsized, so a long value can never squeeze the label away.

## Elevation & Depth

The system is flat and uses tone for depth. Cards, cloth headers and the toolbar all have 0dp elevation and no stroke. Depth comes from steps on the surface-container ladder. In light mode a book card is the brightest tone (lowest) on the ground. In dark mode it moves one step up (container), so books never sink below the shelf. The app bar has `liftOnScroll`. The FAB and extended FAB are the only elements that keep Material's default resting shadow. Dialogs dim the background to 0.4.

### Named Rules
**The Tone-Not-Shadow Rule.** Separate a surface from its ground by moving it along the surface-container ladder. Never add card elevation or strokes.

## Shapes

Corners are generous and rounded, and controls are pills. The scale runs 12dp (small), 20dp (medium), 28dp (large) and 32dp (extra-large: dialogs and the cloth header). The default card is 24dp. Note that the direction called for 28dp cards, but the shipped default is 24dp. Only the book card's fore edge reaches 28dp. Buttons, status pills, the speaker picker, avatars and the play button are full pills or circles. Chips use 10dp, text fields 16dp, and the progress track 4dp.

The book card is asymmetric. Its spine side is squarer (10dp top-left and bottom-left) and its fore edge is rounder (28dp top-right and bottom-right), like a bound volume. The 56dp spine band carries a gilt monogram over two short gilt rules (18 by 2dp, 3dp apart). The cloth header repeats the same monogram and rules at 28dp width.

## Components

### Buttons
Tactile pills that square up when pressed (Expressive morph).
- **Shape:** full pill, at least 52dp tall, with 24dp horizontal padding on the filled variant.
- **Primary (filled):** primary fill with on-primary label text.
- **Tonal / Outlined / Text:** secondary-container fill; or a primary label on an outline stroke; or a bare label. All use the label type.
- **Icon:** a 48dp tonal circle.

### Floating Action Button (gilt)
- Extended small FAB filled with tertiary-fixed-dim, with on-tertiary-fixed icon and label. It is the shelf's single warm accent ("Import book").

### Cards / Containers
- **Default:** surface-container-low fill, 24dp corners, 0dp elevation, no stroke, 16dp inner padding.
- **Section:** one step up to surface-container, used for grouped form content with 8dp vertical and 16dp horizontal padding.
- **Selected book:** the fill re-tints to secondary-container and a primary check icon replaces the chevron in the fixed 40dp trailing slot.

### Book Card (signature)
A shelf volume. It has a cloth-coloured spine at the leading edge with the gilt monogram and rules, then the book title, a "Author · Language" meta line in muted body text, and a status pill. A chevron sits in the trailing slot. The card is at least 112dp tall.

### Cloth Header (signature)
The book's own cloth as a full field at the top of the setup screen and as the player cover (300dp tall). It has 32dp corners and 24dp padding. A 44sp gilt monogram with its rules sits beside the gilt cloth title and a muted-gilt meta line.

### Status Pill
- **Style:** a full pill with 4dp vertical and 10dp horizontal padding and 12sp label text. A small leading dot tinted with the status ink sits 6dp from the text. The fill is the status container and the text is the status on-container.
- **State:** state re-tints the pill, and the scene card's ground, in place. Scenes that need the user sit on the book-card tone, all other scenes sit on surface-container-low, and the grid never moves.

### Cast Avatar and Speaker Picker
- **Avatar:** a circle filled with the cast solid, with initials in 800 weight. It is 44dp on character lists and 36dp in review.
- **Speaker picker:** a pill filled with the cast container and set in the on-container colour, with a trailing chevron. It is at least 124dp wide (160dp from 600dp width up). Narrator lines stay neutral.

### Inputs / Fields
- **Style:** Material outlined box with 16dp corners. The stroke uses the outline colour at rest.
- **Focus:** the stroke and the floating hint turn primary.
- **Disabled:** on-surface stroke at 38% alpha.

### Chips
- Assist chips with 10dp corners and label type. Voice chips are tinted from cast containers (male: cast-7, female: cast-9, general: cast-5). Role chips use tertiary-container for protagonist, cast-0 container for villain, and surface-container-highest for background characters.

### Progress
- Expressive indicators in primary on a secondary-container track. Indeterminate progress uses the wavy circular indicator at 56dp. Linear progress is 8dp thick with 4dp track corners.

### Navigation
- A single activity with a surface-coloured MaterialToolbar at 0dp elevation, title in the title type and on-surface icons. The shelf's top bar stays blank except for the overflow menu, and the Display title carries the screen.

### Player Transport
- One 96dp gilt play button (44dp icon), tonal 56dp ±10s buttons, and skip-scene icons in quiet on-surface-variant.

## Do's and Don'ts

### Do:
- **Do** give every project its cloth from `BookCloth.forProject` and use the same cloth on the shelf spine, the setup header and the player cover.
- **Do** give every character its colour from `CastColor`. Register the roster first so the first ten names get distinct slots.
- **Do** show pipeline state with the six-colour status vocabulary: ink dot, container fill and on-container text.
- **Do** separate surfaces with surface-container tone steps at 0dp elevation.
- **Do** keep gilt to one filled control per screen.
- **Do** resolve every colour through a named token that has a night counterpart (or a fixed cloth or gilt value).

### Don't:
- **Don't** put cream or warm-tinted neutrals on the ground. Neutrals stay cool grey-green.
- **Don't** invert or re-tone cloth colours, gilt or Fixed roles in dark mode.
- **Don't** apply dynamic wallpaper colour. The cloth, cast and status palettes are tuned against these exact roles.
- **Don't** add card elevation or strokes to create depth.
- **Don't** colour narrator lines with a cast colour.
- **Don't** shift layout to show a state change. Re-tint in place.
