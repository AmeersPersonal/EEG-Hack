// Where the 3D pigeon stands: an invisible perch (the pigeon layer finds it by id) plus a soft ground
// shadow drawn in CSS, because the 3D scene is seen straight on and cannot show a floor shadow itself.
// With `peek` > 0 he is drawn waist-up: that fraction of his height is hidden below a ledge line, so he can
// be much bigger without needing the floor space (the stage clips him there, see PigeonStage).
export default function Perch({ size, peek = 0, className = '' }: { size: number; peek?: number; className?: string }) {
  return (
    <div className={`perch-wrap ${peek > 0 ? 'peek' : ''} ${className}`} style={{ '--s': `${size}px`, '--peek': peek } as React.CSSProperties} aria-hidden="true">
      <div id="pigeon-perch" data-size={size} data-peek={peek || undefined} />
      <span className="perch-shadow" />
    </div>
  )
}
