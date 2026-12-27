import { AppFunction, AppToolDesc } from 'rapp'
import { session } from './session'

@AppFunction('星河测试')
export class VoiceTools {
  @AppToolDesc('执行星河打卡。用户说“执行星河打卡”或“小雷小雷，执行星河打卡”时，调用一次并播报返回的本轮次数。只在「星河测试」内计数。')
  voice_test_check_in() {
    return session.checkIn()
  }
}
