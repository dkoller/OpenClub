import { Component, type ReactNode } from 'react'
import type { Language } from './language'

const words = {
  de: { failed: 'Diese Seite konnte nicht angezeigt werden.', hint: 'Neu laden hilft meistens; sonst eine andere Seite wählen.', reload: 'Neu laden' },
  en: { failed: 'This page could not be shown.', hint: 'Reloading usually helps; otherwise choose another page.', reload: 'Reload' },
  fr: { failed: 'Cette page n’a pas pu être affichée.', hint: 'Recharger aide généralement ; sinon, choisissez une autre page.', reload: 'Recharger' },
  it: { failed: 'Questa pagina non ha potuto essere visualizzata.', hint: 'Di solito ricaricare aiuta; altrimenti scegli un’altra pagina.', reload: 'Ricarica' },
} satisfies Record<Language, Record<string, string>>

type Props = { language: Language; resetKey: string; children: ReactNode }

/**
 * Keeps one broken page from blanking the whole app (review 2026-11-29): the header and navigation stay, the page
 * says what happened and offers a reload. A page split into its own file that no longer exists after an update
 * (an old tab) lands here too. Moving to another page clears the error. Nothing is sent anywhere.
 */
export class ErrorBoundary extends Component<Props, { failed: boolean }> {
  state = { failed: false }

  static getDerivedStateFromError() {
    return { failed: true }
  }

  componentDidUpdate(previous: Props) {
    if (previous.resetKey !== this.props.resetKey && this.state.failed) this.setState({ failed: false })
  }

  render() {
    if (!this.state.failed) return this.props.children
    const t = words[this.props.language]
    return <div role="alert" className="card pad stack">
      <h1>{t.failed}</h1>
      <p className="muted">{t.hint}</p>
      <button type="button" className="btn primary" onClick={() => window.location.reload()}>{t.reload}</button>
    </div>
  }
}
