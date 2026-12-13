// Where the 3D pigeon stands: an invisible perch (the pigeon layer finds it by id) plus a soft ground
// shadow drawn in CSS, because the 3D scene is seen straight on and cannot show a floor shadow itself.
// With `peek` > 0 he is drawn waist-up: that fraction of his height is hidden below a ledge line, so he can
// be much bigger without needing the floor space (the stage clips him there, see PigeonStage).
// `tuck` (phone): no clip line; the rest of him simply carries on underneath the card layered over him.
export default function Perch({ size, peek = 0, tuck = false, className = '' }: { size: number; peek?: number; tuck?: boolean; className?: string }) {
  return (
    <div className={`perch-wrap ${peek > 0 ? (tuck ? 'tuck' : 'peek') : ''} ${className}`} style={{ '--s': `${size}px`, '--peek': peek } as React.CSSProperties} aria-hidden="true">
      <div id="pigeon-perch" data-size={size} data-peek={peek || undefined} data-tuck={tuck || undefined} />
      <span className="perch-shadow" />
    </div>
  )
}
