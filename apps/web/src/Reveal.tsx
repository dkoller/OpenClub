import { useEffect, useRef, useState, type ReactNode } from 'react'

/**
 * A form for an occasional action stays behind one button until it is needed, so the page shows its content first
 * (design rule, 2026-11-26). Once opened it stays open on this page, and the keyboard focus moves to its first field
 * (or the form itself), so keyboard and screen-reader users are not left at the top of the page.
 */
export function Reveal({ label, open: initiallyOpen = false, quiet = false, children }: {
  label: string; open?: boolean; quiet?: boolean; children: ReactNode
}) {
  const [open, setOpen] = useState(initiallyOpen)
  const [opened, setOpened] = useState(false)
  const area = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (!opened || !area.current) return
    const first = area.current.querySelector<HTMLElement>('input:not([type=hidden]), select, textarea, button')
    ;(first ?? area.current).focus()
  }, [opened])
  if (open) return <div ref={area} tabIndex={-1} className="reveal">{children}</div>
  return <p><button type="button" className={quiet ? 'quiet' : 'btn'} aria-expanded="false" onClick={() => { setOpen(true); setOpened(true) }}>{label}</button></p>
}

/**
 * A part of a page most visits do not need (squad, message, changing the event): a card whose title opens it.
 * Native <details>, so it works with the keyboard and screen readers without script.
 */
export function Fold({ title, children }: { title: ReactNode; children: ReactNode }) {
  return <details className="card pad fold">
    <summary>{title}</summary>
    <div className="stack">{children}</div>
  </details>
}
