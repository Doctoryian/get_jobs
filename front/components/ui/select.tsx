import * as React from "react"
import { createPortal } from "react-dom"
import { AnimatePresence, motion } from "framer-motion"
import { Check, ChevronDown } from "lucide-react"
import { cn } from "@/lib/utils"

type OptionItem = { value: string; label: React.ReactNode }
type OptionProps = Pick<React.ComponentPropsWithoutRef<'option'>, 'value' | 'children'>

export interface SelectProps {
  value?: string
  onChange?: (e: { target: { value: string } }) => void
  placeholder?: string
  className?: string
  id?: string
  disabled?: boolean
  children?: React.ReactNode
}

const Select = React.forwardRef<HTMLDivElement, SelectProps>(
  ({ className, children, value, onChange, placeholder, disabled, id, ...props }, ref) => {
    const [open, setOpen] = React.useState(false)
    const wrapperRef = React.useRef<HTMLDivElement>(null)
    const buttonRef = React.useRef<HTMLButtonElement>(null)
    const dropdownRef = React.useRef<HTMLDivElement>(null)
    const focusOption = React.useRef(false)
    const panelId = React.useId()
    const [dropdownPosition, setDropdownPosition] = React.useState({ top: 0, left: 0, width: 0 })
    const [portalHost, setPortalHost] = React.useState<HTMLElement | null>(null)

    const options = React.useMemo<OptionItem[]>(() => React.Children.toArray(children).flatMap(child =>
      React.isValidElement<OptionProps>(child) && child.type === 'option'
        ? [{ value: String(child.props.value ?? child.props.children), label: child.props.children }]
        : []), [children])

    const selected = options.find((o) => String(value ?? '') === String(o.value))

    function choose(nextValue: string) {
      onChange?.({ target: { value: nextValue } })
      setOpen(false)
      buttonRef.current?.focus()
    }

    const updatePosition = React.useCallback(() => {
      if (buttonRef.current) {
        const rect = buttonRef.current.getBoundingClientRect()
        const panelMaxHeight = 240
        const spaceBelow = window.innerHeight - rect.bottom - 12
        const placeAbove = spaceBelow < Math.min(panelMaxHeight, options.length * 38 + 12) && rect.top > spaceBelow
        setDropdownPosition({
          top: placeAbove ? Math.max(8, rect.top - Math.min(panelMaxHeight, options.length * 38 + 12) - 6) : rect.bottom + 6,
          left: rect.left,
          width: rect.width,
        })
      }
    }, [options.length])

    React.useEffect(() => {
      if (open) {
        const handleUpdate = () => updatePosition()
        window.addEventListener('scroll', handleUpdate, true)
        window.addEventListener('resize', handleUpdate)
        return () => {
          window.removeEventListener('scroll', handleUpdate, true)
          window.removeEventListener('resize', handleUpdate)
        }
      }
    }, [open, updatePosition])

    React.useLayoutEffect(() => {
      if (!open) return
      const inControl = (target: Node) => wrapperRef.current?.contains(target) || dropdownRef.current?.contains(target)
      const dismissOutside = (event: Event) => {
        const target = event.target
        if (target instanceof Node && !inControl(target)) setOpen(false)
      }

      const handleEscape = (event: KeyboardEvent) => {
        if (event.key !== 'Escape') return
        setOpen(false)
        if (event.target instanceof Node && inControl(event.target)) {
          event.preventDefault()
          buttonRef.current?.focus()
        }
      }

      document.addEventListener('mousedown', dismissOutside)
      document.addEventListener('focusin', dismissOutside)
      document.addEventListener('keydown', handleEscape)
      if (focusOption.current) {
        const panel = dropdownRef.current
        const option = panel?.querySelector<HTMLButtonElement>('button[aria-pressed="true"]') ?? panel?.querySelector('button')
        if (panel && option) {
          option.focus({ preventScroll: true })
          const top = panel.getBoundingClientRect().top + panel.clientTop
          const bottom = top + panel.clientHeight
          const choice = option.getBoundingClientRect()
          if (choice.top < top) panel.scrollTop -= top - choice.top
          else if (choice.bottom > bottom) panel.scrollTop += choice.bottom - bottom
        }
      }

      return () => {
        document.removeEventListener('mousedown', dismissOutside)
        document.removeEventListener('focusin', dismissOutside)
        document.removeEventListener('keydown', handleEscape)
      }
    }, [open])

    return (
      <div ref={ref} {...props}>
        <div ref={wrapperRef} className="relative">
          <button
            ref={buttonRef}
            id={id}
            type="button"
            disabled={disabled}
            aria-expanded={open}
            aria-controls={open ? panelId : undefined}
            onClick={event => {
              if (!open) {
                setPortalHost(buttonRef.current?.closest('dialog') ?? document.body)
                updatePosition()
              }
              focusOption.current = !open && event.detail === 0
              setOpen(!open)
            }}
            className={cn(
              "flex h-10 w-full items-center justify-between gap-2 rounded-lg border border-input bg-card px-3 py-2 text-left text-sm text-foreground shadow-[var(--shadow-xs)]",
              "transition-colors duration-150 hover:border-foreground/30",
              disabled
                ? "cursor-not-allowed bg-muted/60 opacity-60"
                : "cursor-pointer focus-visible:outline-none focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/20",
              open && "border-ring ring-2 ring-ring/20",
              className
            )}
          >
            <span className={cn("min-w-0 flex-1 truncate", !selected && "text-muted-foreground")}>
              {selected ? selected.label : (placeholder ?? '')}
            </span>
            <ChevronDown
              aria-hidden="true"
              className={cn(
                "h-4 w-4 shrink-0 text-muted-foreground transition-transform duration-150",
                open && "rotate-180 text-foreground"
              )}
            />
          </button>

          {portalHost && createPortal(
            <AnimatePresence>
              {open && (
                <motion.div
                  ref={dropdownRef}
                  id={panelId}
                  initial={{ opacity: 0, y: -4, scale: 0.985 }}
                  animate={{ opacity: 1, y: 0, scale: 1 }}
                  exit={{ opacity: 0, y: -4, scale: 0.985 }}
                  transition={{ duration: 0.14, ease: [0.16, 1, 0.3, 1] }}
                  className="dropdown-panel"
                  style={{
                    top: `${dropdownPosition.top}px`,
                    left: `${dropdownPosition.left}px`,
                    width: `${dropdownPosition.width}px`,
                  }}
                >
                  <ul className="space-y-0.5">
                    {options.map((o) => {
                      const active = String(value ?? '') === String(o.value)
                      return (
                        <li key={o.value}>
                          <button
                            type="button"
                            aria-pressed={active}
                            onClick={() => choose(o.value)}
                            className={cn(
                              "flex w-full cursor-pointer items-center justify-between gap-2 rounded-md px-2.5 py-2 text-left text-sm transition-colors",
                              "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring",
                              active
                                ? "bg-accent font-medium text-accent-foreground"
                                : "text-popover-foreground hover:bg-muted"
                            )}
                          >
                            <span className="min-w-0 flex-1 truncate">{o.label}</span>
                            {active && <Check aria-hidden="true" className="h-4 w-4 shrink-0 text-primary" />}
                          </button>
                        </li>
                      )
                    })}
                  </ul>
                </motion.div>
              )}
            </AnimatePresence>,
            portalHost
          )}
        </div>
      </div>
    )
  }
)
Select.displayName = "Select"

export { Select }
