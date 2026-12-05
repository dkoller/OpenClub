import type { Language } from './language'

/**
 * The app's language on this device. In the header for everyone, signed in or not (design critique 2026-12-05: in a
 * four-language country a parent on a shared family phone must find it at once), as a compact choice of DE/FR/IT/EN;
 * My profile shows the same choice with its full label under another id.
 */
export function LanguageChoice({ language, label, onChange, id = 'language', compact = false }:
  { language: Language; label: string; onChange: (next: Language) => void; id?: string; compact?: boolean }) {
  if (compact) return <span className="lang"><label className="vh" htmlFor={id}>{label}</label>
    <select id={id} value={language} onChange={event => onChange(event.target.value as Language)}>
      <option value="de" lang="de">DE</option><option value="fr" lang="fr">FR</option>
      <option value="it" lang="it">IT</option><option value="en" lang="en">EN</option>
    </select></span>
  return <p className="field stack"><label htmlFor={id}>{label}</label>
    <select id={id} value={language} onChange={event => onChange(event.target.value as Language)}>
      <option value="de" lang="de">Deutsch</option><option value="fr" lang="fr">Français</option>
      <option value="it" lang="it">Italiano</option><option value="en" lang="en">English</option>
    </select></p>
}
