@file:OptIn(ExperimentalSerializationApi::class)
package moe.fuqiuluo.qqinterface.servlet.transfile

import com.tencent.mobileqq.pb.ByteStringMicro
import com.tencent.mobileqq.transfile.FileMsg
import com.tencent.mobileqq.transfile.api.IProtoReqManager
import com.tencent.mobileqq.transfile.api.impl.ProtoReqManagerImpl
import com.tencent.mobileqq.transfile.protohandler.RichProto
import com.tencent.mobileqq.transfile.protohandler.RichProtoProc
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import moe.fuqiuluo.qqinterface.servlet.BaseSvc
import moe.fuqiuluo.shamrock.helper.Level
import moe.fuqiuluo.shamrock.helper.LogCenter
import moe.fuqiuluo.shamrock.tools.hex2ByteArray
import moe.fuqiuluo.shamrock.tools.slice
import moe.fuqiuluo.shamrock.tools.toHexString
import moe.fuqiuluo.shamrock.utils.PlatformUtils
import moe.fuqiuluo.shamrock.xposed.helper.AppRuntimeFetcher
import protobuf.oidb.TrpcOidb
import protobuf.oidb.cmd0xfc2.Oidb0xfc2ChannelInfo
import protobuf.oidb.cmd0xfc2.Oidb0xfc2MsgApplyDownloadReq
import protobuf.oidb.cmd0xfc2.Oidb0xfc2ReqBody
import protobuf.oidb.cmd0xfc2.Oidb0xfc2RspBody
import mqq.app.MobileQQ
import tencent.im.cs.cmd0x346.cmd0x346
import tencent.im.oidb.cmd0x6d6.oidb_0x6d6
import tencent.im.oidb.cmd0xe37.cmd0xe37
import tencent.im.oidb.oidb_sso
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import moe.fuqiuluo.shamrock.utils.DeflateTools
import java.util.concurrent.atomic.AtomicReference

internal object RichProtoSvc: BaseSvc() {
    suspend fun getGuildFileDownUrl(peerId: String, channelId: String, fileId: String, bizId: Int): String {
        val buffer = sendOidbAW("OidbSvcTrpcTcp.0xfc2_0", 4034, 0, ProtoBuf.encodeToByteArray(
            Oidb0xfc2ReqBody(
            msgCmd = 1200,
            msgBusType = 4202,
            msgChannelInfo = Oidb0xfc2ChannelInfo(
                guildId = peerId.toULong(),
                channelId = channelId.toULong()
            ),
            msgTerminalType = 2,
            msgApplyDownloadReq = Oidb0xfc2MsgApplyDownloadReq(
                fieldId = fileId,
                supportEncrypt = 0
            )
        )
        )) ?: return ""
        val body = oidb_sso.OIDBSSOPkg()
        body.mergeFrom(buffer.slice(4))
        ProtoBuf.decodeFromByteArray<Oidb0xfc2RspBody>(body.bytes_bodybuffer.get().toByteArray()).msgApplyDownloadRsp?.let {
            it.msgDownloadInfo?.let {
                return "https://${it.downloadDomain}${it.downloadUrl}&fname=$fileId&isthumb=0"
            }
        }
        return ""
    }

    suspend fun getGroupFileDownUrl(
        peerId: Long,
        fileId: String,
        bizId: Int = 102
    ): String {
        val buffer = sendOidbAW("OidbSvcTrpcTcp.0x6d6_2", 1750, 2, oidb_0x6d6.ReqBody().apply {
            download_file_req.set(oidb_0x6d6.DownloadFileReqBody().apply {
                uint64_group_code.set(peerId)
                uint32_app_id.set(3)
                uint32_bus_id.set(bizId)
                str_file_id.set(fileId)
            })
        }.toByteArray()) ?: return ""
        val body = oidb_sso.OIDBSSOPkg()
        body.mergeFrom(buffer.slice(4))
        val result = oidb_0x6d6.RspBody().mergeFrom(body.bytes_bodybuffer.get().toByteArray())
        if (body.uint32_result.get() != 0
            || result.download_file_rsp.int32_ret_code.get() != 0) {
            return ""
        }

        val domain = if (!result.download_file_rsp.str_download_dns.has())
                ("https://" + result.download_file_rsp.str_download_ip.get())
        else ("http://" + result.download_file_rsp.str_download_dns.get())
        val downloadUrl = result.download_file_rsp.bytes_download_url.get().toByteArray().toHexString()
        val appId = MobileQQ.getMobileQQ().appId
        val version = PlatformUtils.getQQVersion(MobileQQ.getContext())

        return "$domain/ftn_handler/$downloadUrl/?fname=$fileId&client_proto=qq&client_appid=$appId&client_type=android&client_ver=$version&client_down_type=auto&client_aio_type=unk"
    }

    suspend fun getC2CFileDownUrl(
        fileId: String,
        subId: String,
        retryCnt: Int = 0
    ): String {
        val buffer = sendOidbAW("OidbSvc.0xe37_1200", 3639, 1200, cmd0xe37.Req0xe37().apply {
            bytes_cmd_0x346_req_body.set(ByteStringMicro.copyFrom(cmd0x346.ReqBody().apply {
                uint32_cmd.set(1200)
                uint32_seq.set(1)
                msg_apply_download_req.set(cmd0x346.ApplyDownloadReq().apply {
                    uint64_uin.set(app.longAccountUin)
                    bytes_uuid.set(ByteStringMicro.copyFrom(fileId.toByteArray()))
                    uint32_owner_type.set(2)
                    str_fileidcrc.set(subId)

                })
                uint32_business_id.set(3)
                uint32_client_type.set(104)
                uint32_flag_support_mediaplatform.set(1)
                msg_extension_req.set(cmd0x346.ExtensionReq().apply {
                    uint32_download_url_type.set(1)
                })
            }.toByteArray()))
        }.toByteArray())

        if (buffer == null) {
            if (retryCnt < 5) {
                return getC2CFileDownUrl(fileId, subId, retryCnt + 1)
            }
            return ""
        } else {
            val body = oidb_sso.OIDBSSOPkg()
            body.mergeFrom(buffer.slice(4))
            val result = cmd0x346.RspBody().mergeFrom(cmd0xe37.Resp0xe37().mergeFrom(
                body.bytes_bodybuffer.get().toByteArray()
            ).bytes_cmd_0x346_rsp_body.get().toByteArray())
            if (body.uint32_result.get() != 0 ||
                result.msg_apply_download_rsp.int32_ret_code.has() && result.msg_apply_download_rsp.int32_ret_code.get() != 0) {
                return ""
            }

            val oldData = result.msg_apply_download_rsp.msg_download_info
            //val newData = result[14, 40] NTQQ 文件信息

            val domain = if (oldData.str_download_dns.has()) ("https://" + oldData.str_download_dns.get()) else ("http://" + oldData.rpt_str_downloadip_list.get().first())
            val params = oldData.str_download_url.get()
            val appId = MobileQQ.getMobileQQ().appId
            val version = PlatformUtils.getQQVersion(MobileQQ.getContext())

            return "$domain$params&isthumb=0&client_proto=qq&client_appid=$appId&client_type=android&client_ver=$version&client_down_type=auto&client_aio_type=unk"
        }
    }

    fun getGroupPicDownUrl(
        md5: String
    ): String {
        return "http://gchat.qpic.cn/gchatpic_new/0/0-0-${md5.uppercase()}/0?term=2"
    }

    fun getC2CPicDownUrl(
        md5: String
    ): String {
        return "https://c2cpicdw.qpic.cn/offpic_new/0/123-0-${md5.uppercase()}/0?term=2"
    }

    @Volatile
    private var cachedC2CRKey: String = ""
    @Volatile
    private var cachedC2CRKeyExpireAt: Long = 0L
    @Volatile
    private var cachedGroupRKey: String = ""
    @Volatile
    private var cachedGroupRKeyExpireAt: Long = 0L

    private data class RKeyEntry(val rkey: String, val ttlSec: Long, val type: Int)

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int> {
        var value = 0L
        var shift = 0
        var pos = start
        while (pos < data.size && shift < 64) {
            val b = data[pos++].toInt() and 0xFF
            value = value or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        return value to pos
    }

    private fun skipField(data: ByteArray, wireType: Int, start: Int): Int {
        return when (wireType) {
            0 -> readVarint(data, start).second
            1 -> (start + 8).coerceAtMost(data.size)
            2 -> {
                val (len, next) = readVarint(data, start)
                if (len < 0 || len > data.size - next) data.size else next + len.toInt()
            }
            5 -> (start + 4).coerceAtMost(data.size)
            else -> data.size
        }
    }

    private fun parseRKeyInfo(data: ByteArray): RKeyEntry {
        var rkey = ""
        var ttlSec = 1800L
        var type = 0
        var pos = 0
        while (pos < data.size) {
            val (tag, next) = readVarint(data, pos)
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            pos = next
            when {
                fieldNum == 1 && wireType == 2 -> {
                    val (len, p) = readVarint(data, pos)
                    if (len < 0 || len > data.size - p) break
                    val end = p + len.toInt()
                    rkey = String(data, p, end - p, Charsets.UTF_8)
                    pos = end
                }
                fieldNum == 2 && wireType == 0 -> {
                    val (v, p) = readVarint(data, pos)
                    if (v > 0) ttlSec = v
                    pos = p
                }
                fieldNum == 5 && wireType == 0 -> {
                    val (v, p) = readVarint(data, pos)
                    type = v.toInt()
                    pos = p
                }
                else -> pos = skipField(data, wireType, pos)
            }
        }
        return RKeyEntry(rkey, ttlSec, type)
    }

    private fun parseDownloadRKeyRsp(data: ByteArray): List<RKeyEntry> {
        val list = mutableListOf<RKeyEntry>()
        var pos = 0
        while (pos < data.size) {
            val (tag, next) = readVarint(data, pos)
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            pos = next
            if (fieldNum == 1 && wireType == 2) {
                val (len, p) = readVarint(data, pos)
                if (len < 0 || len > data.size - p) break
                val end = p + len.toInt()
                val entry = parseRKeyInfo(data.copyOfRange(p, end))
                if (entry.rkey.isNotEmpty()) list.add(entry)
                pos = end
            } else {
                pos = skipField(data, wireType, pos)
            }
        }
        return list
    }

    private fun extractRKeys(respBytes: ByteArray): List<RKeyEntry> {
        var pos = 0
        while (pos < respBytes.size) {
            val (tag, next) = readVarint(respBytes, pos)
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            pos = next
            if (fieldNum == 4 && wireType == 2) {
                val (len, p) = readVarint(respBytes, pos)
                if (len < 0 || len > respBytes.size - p) break
                val end = p + len.toInt()
                return parseDownloadRKeyRsp(respBytes.copyOfRange(p, end))
            } else {
                pos = skipField(respBytes, wireType, pos)
            }
        }
        return emptyList()
    }

    private val pendingRKeyRefresh = AtomicReference<CompletableDeferred<Boolean>?>(null)

    private fun appendRKey(baseUrl: String, rkey: String): String {
        return when {
            rkey.startsWith("&") -> "$baseUrl$rkey"
            rkey.startsWith("rkey=") -> "$baseUrl&$rkey"
            else -> "$baseUrl&rkey=$rkey"
        }
    }

    private suspend fun refreshRKeys(): Boolean {
        val newDeferred = CompletableDeferred<Boolean>()
        val isLeader = pendingRKeyRefresh.compareAndSet(null, newDeferred)
        val deferred = if (isLeader) newDeferred else (pendingRKeyRefresh.get() ?: return false)

        var protoReqMgr: IProtoReqManager? = null
        var protoReq: ProtoReqManagerImpl.ProtoReq? = null

        if (isLeader) {
            try {
                val reqBytes = "0a130a05080110ca011206a80602b006011a0208022204080a0814".hex2ByteArray()
                val oidbBytes = ProtoBuf.encodeToByteArray(
                    TrpcOidb(
                        cmd = 0x9067,
                        service = 202,
                        buffer = reqBytes,
                        flag = 0
                    )
                )
                val req = ProtoReqManagerImpl.ProtoReq().apply {
                    ssoCmd = "OidbSvcTrpcTcp.0x9067_202"
                    reqBody = oidbBytes
                    setEasyRetryMode()
                    tryTime = 6000
                    callback = ProtoReqManagerImpl.IProtoRespBack { protoResp, _ ->
                        var ok = false
                        try {
                            val from = protoResp?.resp
                            if (from == null) {
                                LogCenter.log("refreshRKeys ProtoReq resp is null", Level.WARN)
                                return@IProtoRespBack
                            }
                            val raw = from.wupBuffer
                            if (raw == null || raw.isEmpty()) {
                                LogCenter.log("refreshRKeys ProtoReq empty wupBuffer, code=${from.resultCode}", Level.WARN)
                                return@IProtoRespBack
                            }
                            val body = when {
                                raw.size >= 5 && raw[4] == 120.toByte() ->
                                    oidb_sso.OIDBSSOPkg().apply { mergeFrom(DeflateTools.uncompress(raw.slice(4))) }
                                raw[0] == 120.toByte() ->
                                    oidb_sso.OIDBSSOPkg().apply { mergeFrom(DeflateTools.uncompress(raw)) }
                                else -> {
                                    val parsed = runCatching {
                                        if (raw.size > 4) oidb_sso.OIDBSSOPkg().apply { mergeFrom(raw.slice(4)) } else null
                                    }.getOrNull()
                                    if (parsed != null && (parsed.bytes_bodybuffer.get().size() > 0 || parsed.uint32_result.get() != 0)) {
                                        parsed
                                    } else {
                                        oidb_sso.OIDBSSOPkg().apply { mergeFrom(raw) }
                                    }
                                }
                            }
                            if (body.uint32_result.get() != 0) {
                                LogCenter.log(
                                    "refreshRKeys ProtoReq failed, code=${from.resultCode}, ret=${body.uint32_result.get()}",
                                    Level.WARN
                                )
                                return@IProtoRespBack
                            }
                            val bodyBytes = body.bytes_bodybuffer.get().toByteArray()
                            val entries = extractRKeys(bodyBytes)
                            val nowMs = System.currentTimeMillis()
                            val c2cEntry = entries.firstOrNull { it.type == 10 } ?: entries.firstOrNull()
                            val groupEntry = entries.firstOrNull { it.type == 20 } ?: entries.getOrNull(1)
                            if (c2cEntry != null && c2cEntry.rkey.isNotEmpty()) {
                                val ttlMs = (c2cEntry.ttlSec.coerceAtLeast(60L) - 30L) * 1000L
                                cachedC2CRKey = c2cEntry.rkey
                                cachedC2CRKeyExpireAt = nowMs + ttlMs
                                ok = true
                            }
                            if (groupEntry != null && groupEntry.rkey.isNotEmpty()) {
                                val ttlMs = (groupEntry.ttlSec.coerceAtLeast(60L) - 30L) * 1000L
                                cachedGroupRKey = groupEntry.rkey
                                cachedGroupRKeyExpireAt = nowMs + ttlMs
                                ok = true
                            }
                            if (ok) {
                                val desc = entries.joinToString(",") { it.type.toString() + ":" + it.ttlSec + "s" }
                                LogCenter.log("refreshRKeys ok via ProtoReq, entries=$desc", Level.INFO)
                            } else {
                                LogCenter.log(
                                    "refreshRKeys ProtoReq empty entries, code=${from.resultCode}, body=${bodyBytes.toHexString().take(80)}",
                                    Level.WARN
                                )
                            }
                        } catch (e: Throwable) {
                            LogCenter.log("refreshRKeys ProtoReq parse error: ${e.message}", Level.WARN)
                        } finally {
                            pendingRKeyRefresh.compareAndSet(newDeferred, null)
                            if (!newDeferred.isCompleted) {
                                newDeferred.complete(ok)
                            }
                        }
                    }
                }
                protoReq = req
                val mgr = AppRuntimeFetcher.appRuntime.getRuntimeService(IProtoReqManager::class.java, "all")
                protoReqMgr = mgr
                mgr.sendProtoReq(req)
            } catch (e: Throwable) {
                LogCenter.log("refreshRKeys ProtoReq send error: ${e.message}", Level.WARN)
                pendingRKeyRefresh.compareAndSet(newDeferred, null)
                if (!newDeferred.isCompleted) newDeferred.complete(false)
                return false
            }
        }

        val res = withTimeoutOrNull(6000L) { deferred.await() }
        if (res == null) {
            if (isLeader) {
                val localReq = protoReq
                runCatching { if (localReq != null) protoReqMgr?.cancelReq(localReq) }
                pendingRKeyRefresh.compareAndSet(newDeferred, null)
                if (!newDeferred.isCompleted) newDeferred.complete(false)
                LogCenter.log("refreshRKeys ProtoReq timeout (6s)", Level.WARN)
            }
            return false
        }
        return res
    }

    suspend fun getC2CRKey(): String {
        if (cachedC2CRKey.isNotEmpty() && System.currentTimeMillis() < cachedC2CRKeyExpireAt) {
            return cachedC2CRKey
        }
        refreshRKeys()
        return if (System.currentTimeMillis() < cachedC2CRKeyExpireAt) cachedC2CRKey else ""
    }

    suspend fun getGroupRKey(): String {
        if (cachedGroupRKey.isNotEmpty() && System.currentTimeMillis() < cachedGroupRKeyExpireAt) {
            return cachedGroupRKey
        }
        refreshRKeys()
        return if (System.currentTimeMillis() < cachedGroupRKeyExpireAt) cachedGroupRKey else ""
    }

    private suspend fun resolveNtPicUrl(rawUrl: String?, isGroup: Boolean): String? {
        val raw = rawUrl?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val baseUrl = when {
            raw.startsWith("http://") || raw.startsWith("https://") -> raw
            raw.startsWith("/download") -> "https://multimedia.nt.qq.com.cn$raw"
            raw.startsWith("/") -> if (isGroup) "https://gchat.qpic.cn$raw" else "https://c2cpicdw.qpic.cn$raw"
            else -> return null
        }
        if (baseUrl.contains("multimedia.nt.qq.com.cn") && !baseUrl.contains("rkey=")) {
            val useGroupRKey = baseUrl.contains("appid=1407") || (isGroup && !baseUrl.contains("appid=1406"))
            val rkey = if (useGroupRKey) getGroupRKey() else getC2CRKey()
            if (rkey.isNotEmpty()) {
                return appendRKey(baseUrl, rkey)
            }
            if (isGroup) return null
        }
        return baseUrl
    }

    suspend fun getC2CPicDownUrl(
        md5: String,
        originImageUrl: String?
    ): String {
        return resolveNtPicUrl(originImageUrl, isGroup = false) ?: getC2CPicDownUrl(md5)
    }

    suspend fun getGroupPicDownUrl(
        md5: String,
        originImageUrl: String?
    ): String {
        return resolveNtPicUrl(originImageUrl, isGroup = true) ?: getGroupPicDownUrl(md5)
    }


    fun getGuildPicDownUrl(md5: String): String {
        return "https://gchat.qpic.cn/qmeetpic/0/0-0-${md5.uppercase()}/0?term=2"
    }

    suspend fun getC2CVideoDownUrl(
        peerId: String,
        md5Hex: String,
        fileUUId: String
    ): String {
        return suspendCancellableCoroutine {
            val runtime = AppRuntimeFetcher.appRuntime
            val richProtoReq = RichProto.RichProtoReq()
            val downReq: RichProto.RichProtoReq.ShortVideoDownReq = RichProto.RichProtoReq.ShortVideoDownReq()
            downReq.selfUin = runtime.currentAccountUin
            downReq.peerUin = peerId
            downReq.secondUin = peerId
            downReq.uinType = FileMsg.UIN_BUDDY
            downReq.agentType = 0
            downReq.chatType = 1
            downReq.troopUin = peerId
            downReq.clientType = 2
            downReq.fileId = fileUUId
            downReq.md5 = md5Hex.hex2ByteArray()
            downReq.busiType = FileTransfer.BUSI_TYPE_SHORT_VIDEO
            downReq.subBusiType = 0
            downReq.fileType = FileTransfer.VIDEO_FORMAT_MP4
            downReq.downType = 1
            downReq.sceneType = 1
            richProtoReq.callback = RichProtoProc.RichProtoCallback { _, resp ->
                if (resp.resps.isEmpty() || resp.resps.first().errCode != 0) {
                    LogCenter.log("requestDownPrivateVideo: ${resp.resps.firstOrNull()?.errCode}", Level.WARN)
                    it.resume("")
                } else {
                    val videoDownResp = resp.resps.first() as RichProto.RichProtoResp.ShortVideoDownResp
                    val url = StringBuilder()
                    url.append(videoDownResp.mIpList.random().getServerUrl("http://"))
                    url.append(videoDownResp.mUrl)
                    it.resume(url.toString())
                }
            }
            richProtoReq.protoKey = RichProtoProc.SHORT_VIDEO_DW
            richProtoReq.reqs.add(downReq)
            richProtoReq.protoReqMgr = runtime.getRuntimeService(IProtoReqManager::class.java, "all")
            RichProtoProc.procRichProtoReq(richProtoReq)
        }
    }

    suspend fun getGroupVideoDownUrl(
        peerId: String,
        md5Hex: String,
        fileUUId: String
    ): String {
        return suspendCancellableCoroutine {
            val runtime = AppRuntimeFetcher.appRuntime
            val richProtoReq = RichProto.RichProtoReq()
            val downReq: RichProto.RichProtoReq.ShortVideoDownReq = RichProto.RichProtoReq.ShortVideoDownReq()
            downReq.selfUin = runtime.currentAccountUin
            downReq.peerUin = peerId
            downReq.secondUin = peerId
            downReq.uinType = FileMsg.UIN_TROOP
            downReq.agentType = 0
            downReq.chatType = 1
            downReq.troopUin = peerId
            downReq.clientType = 2
            downReq.fileId = fileUUId
            downReq.md5 = md5Hex.hex2ByteArray()
            downReq.busiType = FileTransfer.BUSI_TYPE_SHORT_VIDEO
            downReq.subBusiType = 0
            downReq.fileType = FileTransfer.VIDEO_FORMAT_MP4
            downReq.downType = 1
            downReq.sceneType = 1
            richProtoReq.callback = RichProtoProc.RichProtoCallback { _, resp ->
                if (resp.resps.isEmpty() || resp.resps.first().errCode != 0) {
                    LogCenter.log("requestDownGroupVideo: ${resp.resps.firstOrNull()?.errCode}", Level.WARN)
                    it.resume("")
                } else {
                    val videoDownResp = resp.resps.first() as RichProto.RichProtoResp.ShortVideoDownResp
                    val url = StringBuilder()
                    url.append(videoDownResp.mIpList.random().getServerUrl("http://"))
                    url.append(videoDownResp.mUrl)
                    it.resume(url.toString())
                }
            }
            richProtoReq.protoKey = RichProtoProc.SHORT_VIDEO_DW
            richProtoReq.reqs.add(downReq)
            richProtoReq.protoReqMgr = runtime.getRuntimeService(IProtoReqManager::class.java, "all")
            RichProtoProc.procRichProtoReq(richProtoReq)
        }
    }

    suspend fun getC2CPttDownUrl(
        peerId: String,
        fileUUId: String
    ): String {
        return suspendCancellableCoroutine {
            val runtime = AppRuntimeFetcher.appRuntime
            val richProtoReq = RichProto.RichProtoReq()
            val pttDownReq: RichProto.RichProtoReq.C2CPttDownReq = RichProto.RichProtoReq.C2CPttDownReq()
            pttDownReq.selfUin = runtime.currentAccountUin
            pttDownReq.peerUin = peerId
            pttDownReq.secondUin = peerId
            pttDownReq.uinType = FileMsg.UIN_BUDDY
            pttDownReq.busiType = 1002
            pttDownReq.uuid = fileUUId
            pttDownReq.storageSource = "pttcenter"
            pttDownReq.isSelfSend = false

            pttDownReq.voiceType = 1
            pttDownReq.downType = 1
            richProtoReq.callback = RichProtoProc.RichProtoCallback { _, resp ->
                if (resp.resps.isEmpty() || resp.resps.first().errCode != 0) {
                    LogCenter.log("requestDownPrivateVoice: ${resp.resps.firstOrNull()?.errCode}", Level.WARN)
                    it.resume("")
                } else {
                    val pttDownResp = resp.resps.first() as RichProto.RichProtoResp.C2CPttDownResp
                    val url = StringBuilder()
                    url.append(pttDownResp.downloadUrl)
                    url.append("&client_proto=qq&client_appid=${MobileQQ.getMobileQQ().appId}&client_type=android&client_ver=${PlatformUtils.getQQVersion(MobileQQ.getContext())}&client_down_type=auto&client_aio_type=unk")
                    it.resume(url.toString())
                }
            }
            richProtoReq.protoKey = RichProtoProc.C2C_PTT_DW
            richProtoReq.reqs.add(pttDownReq)
            richProtoReq.protoReqMgr = runtime.getRuntimeService(IProtoReqManager::class.java, "all")
            RichProtoProc.procRichProtoReq(richProtoReq)
        }
    }

    suspend fun getGroupPttDownUrl(
        peerId: String,
        md5Hex: String,
        fileUUId: String
    ): String {
        return suspendCancellableCoroutine {
            val runtime = AppRuntimeFetcher.appRuntime
            val richProtoReq = RichProto.RichProtoReq()
            val groupPttDownReq: RichProto.RichProtoReq.GroupPttDownReq = RichProto.RichProtoReq.GroupPttDownReq()
            groupPttDownReq.selfUin = runtime.currentAccountUin
            groupPttDownReq.peerUin = peerId
            groupPttDownReq.secondUin = peerId
            groupPttDownReq.uinType = FileMsg.UIN_TROOP
            groupPttDownReq.groupFileID = 0
            groupPttDownReq.groupFileKey = fileUUId
            groupPttDownReq.md5 = md5Hex.hex2ByteArray()
            groupPttDownReq.voiceType = 1
            groupPttDownReq.downType = 1
            richProtoReq.callback = RichProtoProc.RichProtoCallback { _, resp ->
                if (resp.resps.isEmpty() || resp.resps.first().errCode != 0) {
                    LogCenter.log("requestDownGroupVoice: ${resp.resps.firstOrNull()?.errCode}", Level.WARN)
                    it.resume("")
                } else {
                    val pttDownResp = resp.resps.first() as RichProto.RichProtoResp.GroupPttDownResp
                    val url = StringBuilder()
                    url.append("http://")
                    url.append(pttDownResp.domainV4V6)
                    url.append(pttDownResp.urlPath)
                    url.append("&client_proto=qq&client_appid=${MobileQQ.getMobileQQ().appId}&client_type=android&client_ver=${
                        PlatformUtils.getQQVersion(
                            MobileQQ.getContext())}&client_down_type=auto&client_aio_type=unk")
                    it.resume(url.toString())
                }
            }
            richProtoReq.protoKey = RichProtoProc.GRP_PTT_DW
            richProtoReq.reqs.add(groupPttDownReq)
            richProtoReq.protoReqMgr = runtime.getRuntimeService(IProtoReqManager::class.java, "all")
            RichProtoProc.procRichProtoReq(richProtoReq)
        }
    }

    suspend fun getGuildPttDownUrl(
        peerId: String,
        md5Hex: String,
        fileUUId: String
    ): String {
        return "unsupported"
    }
}
