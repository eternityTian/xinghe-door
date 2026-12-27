import { appContext } from 'rapp'
import { VoiceTools } from './VoiceTools'
import { session } from './session'
import { GlassesScene, PhoneScene } from './scenes'

export async function main(_argv: string[]) {
  await session.start()
  await appContext.runScene(GlassesScene, { on: 'glasses' })
  try {
    const registration = await appContext.provideAppFunction(new VoiceTools())
    session.register(registration.functions.some(fn => fn.name === 'voice_test_check_in'))
  } catch (error) {
    console.warn('[VoiceTest] register', String(error))
    session.register(false)
  }

  try {
    await appContext.runScene(PhoneScene, { on: 'phone' })
  } catch (error) {
    // The phone dashboard is optional. Keep the HUD usable on its own.
    console.warn('[VoiceTest] phone', String(error))
  }
}
