import { useEffect, useState } from 'react'
import type { Language } from './language'
import { formatDate, formatDayTime } from './dates'
import { fill } from './EventBits'
import { deviceName, endOtherSignIns, endSignIn, readSignIns, type SignIn } from './signIns'

const words = {
  de: { title: 'Wo du angemeldet bist', hint: 'Eine Anmeldung endet nach 14 Tagen ohne Nutzung, spätestens nach 90 Tagen. Melde ein Gerät ab, das du nicht mehr hast oder mit anderen teilst.', here: 'Dieses Gerät', unknown: 'Unbekanntes Gerät', since: 'Angemeldet am {date}', used: 'Zuletzt genutzt {when}', ends: 'Endet spätestens am {date}', end: 'Abmelden', endOthers: 'Überall sonst abmelden', ended: 'Abgemeldet.', endedOthers: 'Alle anderen Geräte sind abgemeldet.', onlyHere: 'Du bist nur auf diesem Gerät angemeldet.', failed: 'Nicht möglich. Bitte später nochmals versuchen.', loading: 'Wird geladen…' },
  en: { title: 'Where you are signed in', hint: 'A sign-in ends after 14 days without use, 90 days at most. Sign out a device you no longer have or share with others.', here: 'This device', unknown: 'Unknown device', since: 'Signed in on {date}', used: 'Last used {when}', ends: 'Ends {date} at the latest', end: 'Sign out', endOthers: 'Sign out everywhere else', ended: 'Signed out.', endedOthers: 'All other devices are signed out.', onlyHere: 'You are signed in on this device only.', failed: 'Not possible. Please try again later.', loading: 'Loading…' },
  fr: { title: 'Où vous êtes connecté·e', hint: 'Une connexion prend fin après 14 jours sans utilisation, au plus tard après 90 jours. Déconnectez un appareil que vous n’avez plus ou que vous partagez.', here: 'Cet appareil', unknown: 'Appareil inconnu', since: 'Connecté·e le {date}', used: 'Dernière utilisation {when}', ends: 'Prend fin au plus tard le {date}', end: 'Déconnecter', endOthers: 'Déconnecter partout ailleurs', ended: 'Déconnecté.', endedOthers: 'Tous les autres appareils sont déconnectés.', onlyHere: 'Vous n’êtes connecté·e que sur cet appareil.', failed: 'Impossible. Veuillez réessayer plus tard.', loading: 'Chargement…' },
  it: { title: 'Dove sei connesso', hint: 'Un accesso termina dopo 14 giorni senza utilizzo, al più tardi dopo 90 giorni. Disconnetti un dispositivo che non hai più o che condividi.', here: 'Questo dispositivo', unknown: 'Dispositivo sconosciuto', since: 'Accesso il {date}', used: 'Ultimo utilizzo {when}', ends: 'Termina al più tardi il {date}', end: 'Disconnetti', endOthers: 'Disconnetti ovunque altrove', ended: 'Disconnesso.', endedOthers: 'Tutti gli altri dispositivi sono disconnessi.', onlyHere: 'Sei connesso solo su questo dispositivo.', failed: 'Non possibile. Riprova più tardi.', loading: 'Caricamento…' },
} satisfies Record<Language, Record<string, string>>

/** My profile → where I am signed in (OpenAPI 1.43.0): every sign-in of my account, and signing out the others. */
export function SignIns({ language, csrfToken }: { language: Language; csrfToken: string }) {
  const t = words[language]
  const [signIns, setSignIns] = useState<SignIn[] | null>(null)
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState<{ ok: boolean; text: string } | null>(null)
  const load = () => readSignIns().then(result => { if (result !== 'denied') setSignIns(result) })
  useEffect(() => { load().catch(() => setNotice({ ok: false, text: t.failed })) }, [])
  async function run(action: () => Promise<string>, done: string) {
    setBusy(true); setNotice(null)
    try {
      const outcome = await action()
      setNotice(outcome === 'failed' ? { ok: false, text: t.failed } : { ok: true, text: done })
      await load()
    } catch { setNotice({ ok: false, text: t.failed }) } finally { setBusy(false) }
  }
  const others = signIns?.filter(signIn => !signIn.current) ?? []
  return <section aria-labelledby="sign-ins" className="card pad stack">
    <h2 id="sign-ins">{t.title}</h2>
    <p className="muted small">{t.hint}</p>
    {signIns === null && !notice && <p role="status">{t.loading}</p>}
    {signIns !== null && <ul className="rows">
      {signIns.map(signIn => <li key={signIn.id} className="row todo">
        <div>
          <strong>{signIn.current ? t.here : signIn.device ? deviceName(signIn.device, language) : t.unknown}</strong>
          {signIn.current && signIn.device && <span className="muted"> · {deviceName(signIn.device, language)}</span>}
          <p className="muted small">{fill(t.since, { date: formatDate(signIn.signedInAt) })}
            {!signIn.current && <> · {fill(t.used, { when: formatDayTime(signIn.lastUsedAt, language) })}</>}
            {' · '}{fill(t.ends, { date: formatDate(signIn.endsAt) })}</p>
        </div>
        {!signIn.current && <button type="button" className="btn" disabled={busy}
          onClick={() => { void run(() => endSignIn(signIn.id, csrfToken), t.ended) }}>{t.end}</button>}
      </li>)}
    </ul>}
    {signIns !== null && (others.length > 1
      ? <button type="button" className="btn" disabled={busy} onClick={() => { void run(() => endOtherSignIns(csrfToken), t.endedOthers) }}>{t.endOthers}</button>
      : others.length === 0 && <p className="muted">{t.onlyHere}</p>)}
    {notice && <p role={notice.ok ? 'status' : 'alert'}>{notice.text}</p>}
  </section>
}
