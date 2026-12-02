const UUID = '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}'
const UUID_PATTERN = new RegExp(`^${UUID}$`, 'i')
const REVIEWED_PATTERN = new RegExp(`^rv_(${UUID})_(${UUID})$`, 'i')

export function isResumeId(id: string) {
  return UUID_PATTERN.test(id)
}

export function reviewedSource(id: unknown) {
  const match = typeof id === 'string' ? REVIEWED_PATTERN.exec(id) : null
  return match ? { sourceId: match[1], versionId: match[2] } : null
}

export const reviewedId = (sourceId: string, versionId: string) => `rv_${sourceId}_${versionId}`
