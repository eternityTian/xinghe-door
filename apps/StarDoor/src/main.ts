import { appContext } from 'rapp'
import { GlassesScene, PhoneScene } from './scenes'
import { session } from './session'

export async function main(argv: string[]) {
  await session.load(Array.isArray(argv) && argv.length === 0)
  await appContext.runScene(GlassesScene, {on:'glasses'})
  try {
    await appContext.runScene(PhoneScene, {on:'phone'})
    session.ready()
  } catch {
    session.stop()
  }
}
