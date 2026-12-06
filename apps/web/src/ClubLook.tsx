import { useState, type FormEvent } from 'react'
import type { Language } from './language'
import {
  BUTTON_SHAPES, DEFAULT_COLOUR, HEADING_STYLES, MAX_LOGO_BYTES, accentPalette, readable, removeLogo, setLook, uploadLogo,
  type ButtonShape, type HeadingStyle, type LookOutcome,
} from './clubLook'
import { logoUrl, type PublicClub } from './publicClub'

const words = {
  de: { title: 'Farben, Stil und Logo', intro: 'So sieht die App aus wie euer Verein: Farbe der Knöpfe, eine Akzentfarbe für Markierungen, Schrift der Überschriften, Form der Knöpfe und das Logo oben links, auch auf der Anmeldeseite.', colour: 'Vereinsfarbe', accent: 'Akzentfarbe', accentHint: 'Für Markierungen, aktive Zustände und Badges. Ohne eigene Akzentfarbe gilt die Vereinsfarbe.', sameAsClub: 'Wie Vereinsfarbe', sample: 'Beispiel', unreadable: 'Weisser Text ist auf dieser Farbe schlecht lesbar. Wähle eine dunklere Farbe.', headings: 'Überschriften', headingStandard: 'Standard', headingSlab: 'Mit Serifen (Zilla Slab)', buttons: 'Knöpfe', buttonStandard: 'Leicht gerundet', buttonPill: 'Ganz rund', saveLook: 'Look speichern', resetLook: 'Standard-Look', logo: 'Logo (PNG oder JPEG, höchstens 200 KB)', current: 'Aktuelles Logo', upload: 'Logo hochladen', remove: 'Logo entfernen', tooBig: 'Das Bild ist grösser als 200 KB oder kein PNG oder JPEG.', saved: 'Gespeichert.', invalid: 'Nicht gespeichert: Farbe, Stil oder Bild passt nicht.', denied: 'Nur eine Administratorin oder ein Administrator mit der Berechtigung «Berechtigungen verwalten» kann das ändern.', failed: 'Nicht gespeichert. Bitte erneut versuchen.' },
  en: { title: 'Colours, style and logo', intro: 'Makes the app look like your club: the colour of buttons, an accent colour for highlights, the typeface of headings, the shape of buttons and the logo at the top left, also on the sign-in page.', colour: 'Club colour', accent: 'Accent colour', accentHint: 'For highlights, active states and badges. Without its own accent colour, the club colour is used.', sameAsClub: 'Same as club colour', sample: 'Example', unreadable: 'White text is hard to read on this colour. Choose a darker one.', headings: 'Headings', headingStandard: 'Standard', headingSlab: 'Slab serif (Zilla Slab)', buttons: 'Buttons', buttonStandard: 'Slightly rounded', buttonPill: 'Fully rounded', saveLook: 'Save look', resetLook: 'Default look', logo: 'Logo (PNG or JPEG, at most 200 KB)', current: 'Current logo', upload: 'Upload logo', remove: 'Remove logo', tooBig: 'The picture is larger than 200 KB or not a PNG or JPEG.', saved: 'Saved.', invalid: 'Not saved: the colour, style or picture is not accepted.', denied: 'Only an administrator with the permission “Manage permissions” can change this.', failed: 'Not saved. Please try again.' },
  fr: { title: 'Couleurs, style et logo', intro: 'L’application prend l’apparence de votre club : couleur des boutons, couleur d’accent pour les mises en évidence, police des titres, forme des boutons et logo en haut à gauche, aussi sur la page de connexion.', colour: 'Couleur du club', accent: 'Couleur d’accent', accentHint: 'Pour les mises en évidence, les états actifs et les badges. Sans couleur d’accent propre, la couleur du club est utilisée.', sameAsClub: 'Comme la couleur du club', sample: 'Exemple', unreadable: 'Le texte blanc est peu lisible sur cette couleur. Choisissez-en une plus foncée.', headings: 'Titres', headingStandard: 'Standard', headingSlab: 'Empattement épais (Zilla Slab)', buttons: 'Boutons', buttonStandard: 'Légèrement arrondis', buttonPill: 'Tout ronds', saveLook: 'Enregistrer l’apparence', resetLook: 'Apparence par défaut', logo: 'Logo (PNG ou JPEG, 200 Ko au plus)', current: 'Logo actuel', upload: 'Téléverser le logo', remove: 'Supprimer le logo', tooBig: 'L’image dépasse 200 Ko ou n’est pas un PNG ou un JPEG.', saved: 'Enregistré.', invalid: 'Non enregistré : couleur, style ou image refusés.', denied: 'Seul un administrateur avec l’autorisation « Gérer les autorisations » peut modifier cela.', failed: 'Non enregistré. Veuillez réessayer.' },
  it: { title: 'Colori, stile e logo', intro: 'L’app prende l’aspetto della tua società: colore dei pulsanti, un colore d’accento per le evidenziazioni, carattere dei titoli, forma dei pulsanti e logo in alto a sinistra, anche nella pagina di accesso.', colour: 'Colore della società', accent: 'Colore d’accento', accentHint: 'Per evidenziazioni, stati attivi e badge. Senza un colore d’accento proprio vale il colore della società.', sameAsClub: 'Come il colore della società', sample: 'Esempio', unreadable: 'Il testo bianco si legge male su questo colore. Scegline uno più scuro.', headings: 'Titoli', headingStandard: 'Standard', headingSlab: 'Con grazie spesse (Zilla Slab)', buttons: 'Pulsanti', buttonStandard: 'Leggermente arrotondati', buttonPill: 'Completamente rotondi', saveLook: 'Salva aspetto', resetLook: 'Aspetto predefinito', logo: 'Logo (PNG o JPEG, al massimo 200 KB)', current: 'Logo attuale', upload: 'Carica logo', remove: 'Rimuovi logo', tooBig: 'L’immagine supera 200 KB o non è un PNG o un JPEG.', saved: 'Salvato.', invalid: 'Non salvato: colore, stile o immagine non accettati.', denied: 'Solo un amministratore con l’autorizzazione «Gestire le autorizzazioni» può cambiarlo.', failed: 'Non salvato. Riprova.' },
} satisfies Record<Language, Record<string, string>>

/**
 * Administration → Settings: the club's colours, style and logo (OpenAPI 1.48.0, decision 104; accent 1.49.0, decision
 * 105; heading style and button shape 1.50.0, decision 106). The club colour is checked here as on the server (white
 * text on it at least 4.5:1) and previewed on a sample button; the accent is any colour, or none (then the club colour
 * is used). Heading style and button shape are previewed with the same classes the stylesheet applies to the whole
 * page. The logo is checked for type and size before it is sent.
 */
export function ClubLook({ language, csrfToken, look, onChanged }:
  { language: Language; csrfToken: string; look: PublicClub | null; onChanged: () => void }) {
  const t = words[language]
  const [colour, setColourDraft] = useState(look?.brandColor ?? DEFAULT_COLOUR)
  const [accent, setAccentDraft] = useState<string | null>(look?.accentColor ?? null)
  const [heading, setHeading] = useState<HeadingStyle>(look?.headingStyle ?? 'standard')
  const [shape, setShape] = useState<ButtonShape>(look?.buttonShape ?? 'standard')
  const [file, setFile] = useState<File | null>(null)
  const [fileError, setFileError] = useState(false)
  const [notice, setNotice] = useState<'saved' | Exclude<LookOutcome, 'ok'> | null>(null)
  const [busy, setBusy] = useState(false)
  const ok = readable(colour)
  const customised = look && (look.brandColor || look.accentColor || look.headingStyle !== 'standard' || look.buttonShape !== 'standard')
  const shownAccent = accent ?? colour
  const accentText = accent ? accentPalette(accent).accentText : '#ffffff'
  const headingLabels: Record<HeadingStyle, string> = { standard: t.headingStandard, slab: t.headingSlab }
  const buttonLabels: Record<ButtonShape, string> = { standard: t.buttonStandard, pill: t.buttonPill }

  async function run(action: () => Promise<LookOutcome>) {
    setBusy(true); setNotice(null)
    try {
      const outcome = await action()
      if (outcome === 'ok') { setNotice('saved'); onChanged() }
      else setNotice(outcome)
    } catch { setNotice('failed') } finally { setBusy(false) }
  }
  function choose(next: File | null) {
    const fits = !next || ((next.type === 'image/png' || next.type === 'image/jpeg') && next.size > 0 && next.size <= MAX_LOGO_BYTES)
    setFileError(!fits); setFile(fits ? next : null)
  }
  async function upload(event: FormEvent) {
    event.preventDefault()
    if (file) await run(() => uploadLogo(file, csrfToken))
  }

  return <section className="card pad stack" aria-labelledby="club-look">
    <h2 id="club-look">{t.title}</h2>
    <p className="muted">{t.intro}</p>
    <div className="field stack">
      <label htmlFor="club-colour">{t.colour}</label>
      <span className="actions">
        <input id="club-colour" type="color" value={colour} disabled={busy}
          onChange={event => { setColourDraft(event.target.value.toLowerCase()); setNotice(null) }} />
        <span className="muted">{colour}</span>
        <span className={`btn primary sample${shape === 'pill' ? ' is-pill' : ''}`} style={{ background: colour, borderColor: colour }} aria-hidden="true">{t.sample}</span>
      </span>
      {!ok && <p role="alert">{t.unreadable}</p>}
      <label htmlFor="club-accent">{t.accent}</label>
      <p className="muted small">{t.accentHint}</p>
      <span className="actions">
        <input id="club-accent" type="color" value={shownAccent} disabled={busy}
          onChange={event => { setAccentDraft(event.target.value.toLowerCase()); setNotice(null) }} />
        <span className="muted">{shownAccent}</span>
        <span className={`btn sample${shape === 'pill' ? ' is-pill' : ''}`} style={{ background: shownAccent, borderColor: shownAccent, color: accentText }} aria-hidden="true">{t.sample}</span>
        {accent && <button type="button" className="btn" disabled={busy}
          onClick={() => { setAccentDraft(null); setNotice(null) }}>{t.sameAsClub}</button>}
      </span>
      <label htmlFor="club-headings">{t.headings}</label>
      <span className="actions">
        <select id="club-headings" value={heading} disabled={busy}
          onChange={event => { setHeading(event.target.value as HeadingStyle); setNotice(null) }}>
          {HEADING_STYLES.map(style => <option key={style} value={style}>{headingLabels[style]}</option>)}
        </select>
        <strong className={heading === 'slab' ? 'is-slab' : undefined} aria-hidden="true">{t.title}</strong>
      </span>
      <label htmlFor="club-buttons">{t.buttons}</label>
      <select id="club-buttons" value={shape} disabled={busy}
        onChange={event => { setShape(event.target.value as ButtonShape); setNotice(null) }}>
        {BUTTON_SHAPES.map(option => <option key={option} value={option}>{buttonLabels[option]}</option>)}
      </select>
      <span className="actions">
        <button type="button" className="btn primary" disabled={busy || !ok}
          onClick={() => { void run(() => setLook({ brandColor: colour, accentColor: accent, headingStyle: heading, buttonShape: shape }, csrfToken)) }}>{t.saveLook}</button>
        {customised && <button type="button" className="btn" disabled={busy}
          onClick={() => {
            setColourDraft(DEFAULT_COLOUR); setAccentDraft(null); setHeading('standard'); setShape('standard')
            void run(() => setLook({ brandColor: null, accentColor: null, headingStyle: 'standard', buttonShape: 'standard' }, csrfToken))
          }}>{t.resetLook}</button>}
      </span>
    </div>
    <form className="field stack" onSubmit={event => { void upload(event) }}>
      {look?.logoVersion && <p><span className="muted">{t.current}</span><br />
        <img className="logo-preview" src={logoUrl(look.logoVersion)} alt={t.current} /></p>}
      <label htmlFor="club-logo">{t.logo}</label>
      <input id="club-logo" type="file" accept="image/png,image/jpeg" disabled={busy}
        onChange={event => choose(event.target.files?.[0] ?? null)} />
      {fileError && <p role="alert">{t.tooBig}</p>}
      <span className="actions">
        <button type="submit" className="btn primary" disabled={busy || !file}>{t.upload}</button>
        {look?.logoVersion && <button type="button" className="btn" disabled={busy}
          onClick={() => { void run(() => removeLogo(csrfToken)) }}>{t.remove}</button>}
      </span>
    </form>
    {notice && <p role={notice === 'saved' ? 'status' : 'alert'}>{t[notice]}</p>}
  </section>
}
