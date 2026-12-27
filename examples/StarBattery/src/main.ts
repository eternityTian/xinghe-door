import { appContext } from 'rapp'
import { GlassesScene, PhoneScene } from './scenes'
import { session } from './session'

export async function main(_argv: string[]) {
  await session.load()
  await appContext.runScene(GlassesScene, {on:'glasses'})
  try { await appContext.runScene(PhoneScene, {on:'phone'}) }
  catch { /* The phone scene is optional while using the glasses. */ }
}
