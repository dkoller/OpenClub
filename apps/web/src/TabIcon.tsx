/**
 * Small line icons for the main menu, so the entries are told apart at a glance (design critique 2026-12-05). Drawn in
 * the text colour and hidden from screen readers: the label next to each says the same.
 */
const shapes = {
  start: <path d="M3 11.5 12 4l9 7.5M5.5 9.5V20h5v-5.5h3V20h5V9.5" />,
  schedule: <><rect x="3.5" y="5" width="17" height="15.5" rx="2" /><path d="M3.5 10h17M8 3v4M16 3v4" /></>,
  family: <><circle cx="9" cy="8" r="3" /><path d="M3.5 20c0-3.2 2.5-5.5 5.5-5.5s5.5 2.3 5.5 5.5" /><circle cx="17" cy="9.5" r="2.3" /><path d="M16 14.6c2.6 0 4.6 2 4.6 4.9" /></>,
  team: <path d="M8.5 3.5 3.5 6l1.8 4 2.2-1v11.5h9V9l2.2 1 1.8-4-5-2.5c-.4 1.6-1.8 2.8-3.5 2.8S8.9 5.1 8.5 3.5Z" />,
  admin: <><path d="M4 6.5h9M17 6.5h3M4 12h3M11 12h9M4 17.5h11M19 17.5h1" /><circle cx="15" cy="6.5" r="2" /><circle cx="9" cy="12" r="2" /><circle cx="17" cy="17.5" r="2" /></>,
}

export type TabName = keyof typeof shapes

export function TabIcon({ tab }: { tab: TabName }) {
  return <svg aria-hidden="true" focusable="false" viewBox="0 0 24 24" width="22" height="22" fill="none"
    stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">{shapes[tab]}</svg>
}
