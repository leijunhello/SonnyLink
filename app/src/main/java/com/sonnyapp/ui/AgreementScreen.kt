package com.sonnyapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sonnyapp.theme.Accent
import com.sonnyapp.theme.Ink0
import com.sonnyapp.theme.Ink1
import com.sonnyapp.theme.Ink3
import com.sonnyapp.theme.TextHi
import com.sonnyapp.theme.TextLo
import com.sonnyapp.theme.TextMid

/**
 * 首次启动的使用协议与隐私说明。
 *
 * ## 为什么必须点同意才能用
 *
 * 这不是形式主义。本软件会接管手机 Wi-Fi、直接向相机发指令、并把照片写到相册，
 * 用户有权在第一次使用前知道这些边界。把这个页面做成"能划过去"的一闪而过，
 * 等于把责任推给用户。
 *
 * ## 文案口径
 *
 * 只写真实存在的行为，不写"可能""为了改善服务"这类含糊话：
 *  - 没有统计 SDK、没有崩溃上报、没有广告
 *  - 唯一的对外的网络行为是用户自己配置的 WebDAV 归档
 *  - 诊断日志只存在本机，只有用户主动点「复制」才会离开设备
 *
 * 这一段必须和代码保持一致。以后加了任何联网功能，这里要同步改，
 * 否则这份协议就是假的。
 */
@Composable
fun AgreementScreen(onAgree: () -> Unit) {
    var accepted by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().background(Ink0).safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Text("使用协议与隐私说明", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = TextHi)
        Spacer(Modifier.height(4.dp))
        Text("SonnyLink · 第三方非官方软件", fontSize = 11.sp, color = TextLo)

        Spacer(Modifier.height(14.dp))

        Column(
            Modifier.weight(1f).fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Ink1)
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Section("一、这是什么")
            Body(
                "本软件是一个开源的索尼相机 Wi-Fi 遥控工具，通过相机自带的" +
                    "「嵌入式智能遥控」接口取景、拍照，并通过 DLNA 浏览卡内照片。\n\n" +
                    "它不是索尼官方产品，与索尼公司没有任何隶属、授权或背书关系。" +
                    "所有功能均为第三方通过公开协议文档与抓包对照实现。"
            )

            Section("二、你可以用它做什么")
            Body(
                "· 连接你自己拥有的相机，实时取景、拍照、调曝光补偿\n" +
                    "· 浏览并下载相机存储卡里的 JPEG 照片\n" +
                    "· 把下载的照片自动归档到你自己的 NAS（WebDAV）\n\n" +
                    "请只连接你本人拥有或已获得明确授权的设备。" +
                    "用它去操作他人设备，后果由使用者自行承担。"
            )

            Section("三、风险与免责")
            Body(
                "本软件按「现状」提供，不附带任何明示或暗示的担保，包括但不限于" +
                    "适销性、特定用途适用性。\n\n" +
                    "在适用法律允许的最大范围内，作者与贡献者不对因使用本软件产生的" +
                    "任何直接或间接损失承担责任，包括但不限于：拍摄失败、错过拍摄时机、" +
                    "照片丢失、设备异常、相机固件行为变化导致的不可用。\n\n" +
                    "相机侧的部分能力（取景帧率、可写参数、RAW/视频传输）由相机固件决定，" +
                    "本软件无法突破。"
            )

            Section("四、隐私：不收集、不上传")
            Body(
                "本软件不包含任何统计、埋点、广告或崩溃上报组件。\n\n" +
                    "· 不收集设备信息、位置、通讯录、照片内容\n" +
                    "· 不向任何服务器发送数据（除了你主动配置的 NAS 归档）\n" +
                    "· 不需要账号，不需要登录，不需要联网权限之外的任何授权\n\n" +
                    "唯一会对外的动作是「自动归档」：照片从相机下载到手机后，" +
                    "按你填写的 WebDAV 地址上传到你自己的服务器。这个地址只有你自己知道，" +
                    "不填就完全不会发生。"
            )

            Section("五、诊断日志")
            Body(
                "本软件会在内存与本机文件里记录连接过程的技术日志（相机返回的错误码、" +
                    "取景流字节数等），用途只有一个：出问题时能定位原因。\n\n" +
                    "这份日志默认只存在你的手机上。只有你主动点「复制」并把它发给别人，" +
                    "它才会离开设备。软件不会自动上传任何日志。\n\n" +
                    "日志里可能包含你相机的型号与固件版本，以及你家 Wi-Fi 的名称 —— " +
                    "对外发送前请自行确认。"
            )

            Section("六、开源许可")
            Body(
                "本软件以 MIT 许可证发布，源码可自由查看、修改、再分发。" +
                    "派生版本请遵循 MIT 许可证保留原始版权声明。\n\n" +
                    "本项目派生自 SonnyLink（https://github.com/XiaoQAQ10086/SonnyLink），" +
                    "上游版权归其贡献者所有，详见仓库内的 LICENSE 与 NOTICE。"
            )

            Spacer(Modifier.height(6.dp))
        }

        Spacer(Modifier.height(12.dp))

        // 勾选而不是"直接一个大按钮"：按钮容易误触，
        // 勾选这个动作本身就是在要求用户停一秒。
        Row(
            Modifier.fillMaxWidth().clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { accepted = !accepted }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(20.dp).clip(CircleShape)
                    .background(if (accepted) Accent else Color.Transparent)
                    .border(1.5.dp, if (accepted) Accent else Ink3, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (accepted) {
                    Text("✓", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                "我已阅读并同意上述协议与隐私说明",
                color = if (accepted) TextHi else TextMid,
                fontSize = 12.sp,
            )
        }

        Spacer(Modifier.height(8.dp))

        Box(
            Modifier.fillMaxWidth().height(50.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (accepted) Accent else Ink1)
                .border(1.dp, if (accepted) Accent else Ink3, RoundedCornerShape(14.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = accepted,
                ) { if (accepted) onAgree() },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (accepted) "同意并继续" else "请先勾选同意",
                color = if (accepted) Color.White else TextLo,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(14.dp))
    Text(title, color = TextHi, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(5.dp))
}

@Composable
private fun Body(text: String) {
    Text(text, color = TextMid, fontSize = 11.5.sp, lineHeight = 18.sp)
}

/** 菜单页底部的「再次查看协议」入口。 */
@Composable
fun AgreementLink(onOpen: () -> Unit) {
    Text(
        "使用协议与隐私说明",
        color = TextLo,
        fontSize = 10.sp,
        modifier = Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
        ) { onOpen() }.padding(4.dp),
    )
}
