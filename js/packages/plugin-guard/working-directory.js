// 工作目录 of conversations started under dsh 0.2.2 (#120). dsh 0.3 records a conversation's directory as
// `workspace-root/change` and ignores the `working-directory/change` records older logs hold, so a
// conversation whose folder was chosen before the upgrade would resume in the app's HOME. When such a
// conversation is opened again, its last recorded directory is set once through dsh's own service, which
// logs the new record; from then on the log needs nothing from here.

const OLD = 'working-directory/change'
const CURRENT = 'workspace-root/change'

/** The directory [session]'s log ends in by an old record no current one follows, or undefined. */
export function carriedDirectory(session) {
  for (let seq = Number(session.seq) - 1; seq >= 0; seq -= 1) {
    const event = session.eventAt(seq)
    if (event?.type === CURRENT) return undefined
    if (event?.type === OLD) return typeof event.data?.cwd === 'string' && event.data.cwd !== '' ? event.data.cwd : undefined
  }
  return undefined
}

export function setupWorkingDirectoryCarry(ctx, { log = () => {} } = {}) {
  // Awaited by the agent's creation: `session/resume` answers with the directory in place.
  ctx.on('agent/created', async ({ agent }) => {
    const directory = agent?.session === undefined ? undefined : carriedDirectory(agent.session)
    if (directory === undefined) return
    try {
      await ctx.get('workingDirectory').set(agent, directory)
      log('info', `working directory of ${agent.session.id} carried over from dsh 0.2.2: ${directory}`)
    } catch (error) {
      // The folder is gone (or not readable now): the conversation goes on in HOME, and the next open tries again.
      log('warn', `working directory ${directory} of ${agent.session.id} not carried over: ${error?.message ?? error}`)
    }
  })
}
