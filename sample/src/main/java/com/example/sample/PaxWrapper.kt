package com.example.sample

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import com.google.protobuf.ByteString
import com.google.protobuf.kotlin.toByteString
import eu.ccv.de.android.external.proto.AndroidCardreader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.bouncycastle.util.encoders.Hex
import tech.ammer.sdk.card.pax.ApduCommandListener
import tech.ammer.sdk.card.pax.PaxEventListener
import tech.ammer.sdk.card.pax.PaxInterface
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.properties.Delegates


object PaxWrapper {

    private val EXTRA_RETURN_CHANNEL: String = "eu.ccv.de.android.cardreader.extra.RESULT_RECEIVER"
    private val EXTRA_REQUEST: String = "eu.ccv.de.android.cardreader.extra.REQUEST"
    private val EXTRA_RESPONSE: String = "eu.ccv.de.android.cardreader.extra.RESPONSE"
    private val EXTRA_FINAL_TRX_MSG_FLAG: String = "eu.ccv.de.android.cardreader.extra.FINAL_TRX_MSG_FLAG"


    private var paxInterface: PaxInterface by Delegates.notNull()

    private var paxEventListener: PaxEventListener? = null
    private var paxInterfaceRef: AtomicReference<PaxInterface?> by Delegates.notNull()
    private var workerContact: WorkerContact? = null
    private var workerNFC: WorkerNFC? = null


    private val ownMessenger: Messenger by lazy { Messenger(InHan()) }
    private var serviceMessenger: Messenger? = null
    private var serviceBound = false

    private val serviceConnection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(componentName: ComponentName, iBinder: IBinder) {
            serviceMessenger = Messenger(iBinder)
            Log.d("ReaderInterfaceTest", "Connected")
            serviceBound = true
        }

        override fun onServiceDisconnected(componentName: ComponentName) {
            serviceMessenger = null
            serviceBound = false
        }
    }

    //    private var icc: IIcc by Delegates.notNull()
//    private var picc: IPicc by Delegates.notNull()
//    private var piccHelper: ICardReaderHelper by Delegates.notNull()
    private var currentTypeAttach: AndroidCardreader.ECardTypes = AndroidCardreader.ECardTypes.TYP_ICC_CRD
    private var attached = false

    val handlerThread = HandlerThread("MyHandlerThread2").also {
        it.start()
    }

    val sendingMessage = AtomicBoolean(false)
    var responseMessage = ""
    var countSleep = 0

    private class InHan : Handler(handlerThread.looper) {
        override fun handleMessage(msg: Message) {
            super.handleMessage(msg)
            try {
                val responseData = msg.data.getByteArray(EXTRA_RESPONSE)
                if (responseData?.isNotEmpty() == true) {
                    val response = AndroidCardreader.ResPinPad.parseFrom(responseData)
                    Log.d("ReaderInterfaceTest", "!!!Response: $response")

                    if ((response.powerOn.atr.isNotEmpty() || response.sendApdu.iccApduRes.isNotEmpty()) && !response.error.hasErrorLog()) {
                        if (!attached) {
                            pause2()
                            attached = true
                            paxEventListener?.attach(object : ApduCommandListener {
                                override fun processCommand(buffer: ByteArray): ByteArray {
                                    Log.d("ReaderInterfaceTest", "sendMessage: ${Hex.toHexString(buffer)}")
                                    sendingMessage.set(true)
                                    sendApdu(buffer, currentTypeAttach)
                                    while (sendingMessage.get()) {
                                        Unit
                                    }
                                    Log.d("ReaderInterfaceTest", "responseMessage: ${Hex.decode(responseMessage).toList()}")
                                    return Hex.decode(responseMessage)
                                }
                            }, PaxInterface.PAX_INTERFACE_CONTACT)
                        } else {
                            if (response.sendApdu.iccApduRes.isNotEmpty()) {
                                responseMessage = response.sendApdu.iccApduRes
                                Log.d("ReaderInterfaceTest", "responseString: $responseMessage")
                                sendingMessage.set(false)
                            } else {
                                Log.d("ReaderInterfaceTest", "responseString empty")
                            }
                        }
                    } else {
                        if (countSleep > 4) {
                            attached = false
                            if (sendingMessage.get()) {
                                responseMessage = "0000"
                                sendingMessage.set(false)
                            }
                            Log.d("ReaderInterfaceTest", "response is empty or error")
                        } else {
                            countSleep++
                        }
                    }
                }
            } catch (e: com.google.protobuf.InvalidProtocolBufferException) {
                e.printStackTrace()
            }
        }
    }

    private fun sendApdu(apdu: ByteArray, cardType: AndroidCardreader.ECardTypes) {
        val request = AndroidCardreader.ReqPinPad
            .newBuilder()
            .setSendApdu(
                AndroidCardreader
                    .ReqCrdIccSendApdu
                    .newBuilder()
                    .setIccApduReqBytes(apdu.toByteString())
                    .build()
            )
            .build()
        Log.d("responseAPduNexi1", "${request.toByteArray().toList()}")
        Log.d("responseAPduNexi2", Hex.toHexString(request.toByteArray()))

        val message = Message.obtain()
        val bundle = Bundle()
        bundle.putBinder(EXTRA_RETURN_CHANNEL, ownMessenger.binder)
        bundle.putByteArray(EXTRA_REQUEST, request.toByteArray())
        bundle.putBoolean(EXTRA_FINAL_TRX_MSG_FLAG, false)
        message.data = bundle
        sendMessage(message)
    }

    private fun sendMessage(message: Message) {
        try {
            if (serviceBound) {
                serviceMessenger!!.send(message)
            }
        } catch (e: RemoteException) {
            Log.d("ReaderInterfaceTest", " sendMessage failed: $e")
        }
    }

    private fun bindReaderService(activity: Activity) {
        Log.d("ReaderInterfaceTest", " bindReaderService")
        val packageNames: List<String> = getRegisteredPackageNames("eu.ccv.de.android.cardreader.BIND", activity)
        val bindServiceIntent = Intent("eu.ccv.de.android.cardreader.BIND")

        if (packageNames.isNotEmpty()) {
            bindServiceIntent.setPackage(packageNames[0])
            activity.bindService(bindServiceIntent, serviceConnection, Context.BIND_AUTO_CREATE)
        }
    }

    @SuppressLint("QueryPermissionsNeeded")
    private fun getRegisteredPackageNames(_intentString: String, activity: Activity): List<String> {
        val pm: PackageManager = activity.packageManager
        val intent = Intent(_intentString)
        val matches = pm.queryIntentServices(intent, 0)
        val packageNames: MutableList<String> = ArrayList()
        for (info in matches) {
            packageNames.add(info.serviceInfo.packageName)
        }
        return packageNames
    }

    var paxEnable = false
        private set

    fun start(context: Context, paxInterface: PaxInterface) {
        try {
//            this.paxEventListener = paxInterface
            PaxWrapper.paxInterface = paxInterface
            paxInterfaceRef = AtomicReference(null)
            paxEnable = true
        } catch (e: Throwable) {
            paxEnable = false
            e.printStackTrace()
        }
    }

    fun attach(activity: AppCompatActivity) {
        bindReaderService(activity)
    }

    private fun sendIccOn() {
        val request = AndroidCardreader
            .ReqPinPad
            .newBuilder()
            .setPowerOn(
                AndroidCardreader
                    .ReqCrdIccPowerOn
                    .newBuilder()
                    .setCrdType(currentTypeAttach)
                    .build()
            )
            .build()
        val message = Message.obtain()
        val bundle = Bundle()
        bundle.putBinder(EXTRA_RETURN_CHANNEL, ownMessenger.binder)
        bundle.putByteArray(EXTRA_REQUEST, request.toByteArray())
        bundle.putBoolean(EXTRA_FINAL_TRX_MSG_FLAG, false)
        message.data = bundle
        Log.d("ReaderInterfaceTest: ", "checkCardIsAttached")
        sendMessage(message)
    }

    fun setEventListener(paxEventListener: PaxEventListener, activity: Activity) {
        this.paxEventListener = paxEventListener
        bindReaderService(activity)
    }

    fun enable() {
        if (workerContact != null && workerContact!!.myJob.isActive || workerNFC != null && workerNFC!!.myJob.isActive) {
            Log.d("PaxWrapper", "PaxWrapper already running")
            workerContact?.resume()
            workerNFC?.resume()

            return
        }

        when (paxInterface) {
            PaxInterface.PAX_INTERFACE_ALL -> {
                workerContact = WorkerContact()
                workerNFC = WorkerNFC()
            }

            PaxInterface.PAX_INTERFACE_CONTACT -> workerContact = WorkerContact()
            PaxInterface.PAX_INTERFACE_NFC -> workerNFC = WorkerNFC()
        }
        workerContact?.start()
        workerNFC?.start()
    }

    fun stop() {
        workerContact?.terminate()
        workerNFC?.terminate()
        clear()
    }

    fun destroy() {
        stop()
        workerContact?.myJob?.cancel()
        workerNFC?.myJob?.cancel()

        workerContact = null
        workerNFC = null
    }

    fun clear() {
        responseMessage = ""
        sendingMessage.set(false)
        attached = false
    }

    fun resume() {
        workerNFC?.resume()
        workerContact?.resume()
    }

    fun getCoroutineContext(): CoroutineScope? {
        return workerNFC?.myJob
    }

    internal class WorkerContact {
        var myJob = CoroutineScope(Dispatchers.IO)

        private val ISO_7816 = 64.toByte()
        private val terminated = AtomicBoolean(false)

        fun start() {
            myJob.launch {
                try {
                    Log.d("PaxWrapper", "WorkerContact started")
                    while (true) {
                        if (!terminated.get()) {
                            if (paxInterfaceRef.get() == null || paxInterfaceRef.get() == PaxInterface.PAX_INTERFACE_CONTACT) {
                                currentTypeAttach = getSelectedCardType(1)
                                sendIccOn()
                            }
                        }
                        delay(2000)
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                Log.d("PaxWrapper", "WorkerContact stopped")
            }
        }

        fun terminate() {
            terminated.set(true)
        }

        fun resume() {
            terminated.set(false)
        }
    }

    private fun getSelectedCardType(position: Int): AndroidCardreader.ECardTypes {
        var cardType = AndroidCardreader.ECardTypes.TYP_ICC_CRD
        when (position) {
            0 -> cardType = AndroidCardreader.ECardTypes.TYP_ICC_CRD
            1 -> cardType = AndroidCardreader.ECardTypes.TYP_CTL_CRD
            2 -> cardType = AndroidCardreader.ECardTypes.TYP_SAM_SLOT1
            3 -> cardType = AndroidCardreader.ECardTypes.TYP_SAM_SLOT2
            4 -> cardType = AndroidCardreader.ECardTypes.TYP_SAM_SLOT3
            5 -> cardType = AndroidCardreader.ECardTypes.TYP_SAM_SLOT4
            6 -> cardType = AndroidCardreader.ECardTypes.TYP_MIFARE_CRD
            7 -> cardType = AndroidCardreader.ECardTypes.TYP_ALL_CRD
        }
        return cardType
    }

    private class WorkerNFC {
        var myJob = CoroutineScope(Dispatchers.IO)
        private val terminated = AtomicBoolean(false)

        fun start() {
            myJob.launch {
                try {
                    Log.d("PaxWrapper", "WorkerNFC started")
                    while (true) {
                        if (!terminated.get())
                            if (paxInterfaceRef.get() == null || paxInterfaceRef.get() == PaxInterface.PAX_INTERFACE_NFC) {

                            }
                        //Prevent high CPU load
                        delay(10)
                    }
                } catch (e: InterruptedException) {
                    e.printStackTrace()
                }
                Log.d("PaxWrapper", "WorkerNFC stopped")
            }
        }

        fun terminate() {
            terminated.set(true)
        }

        fun resume() {
            terminated.set(false)
        }
    }

    fun pause() {
        workerNFC?.terminate()
        workerContact?.terminate()

        paxInterfaceRef.set(null)
    }

    fun pause2() {
        workerContact?.terminate()
        workerNFC?.terminate()
    }

//    companion object {
//        private var paxWrapper: PaxWrapper? = null
//
//        @Throws(Exception::class)
//        fun init(context: Context, paxInterface: PaxInterface): PaxWrapper? {
//            if (paxWrapper == null) {
//                paxWrapper = PaxWrapper(context, paxInterface)
//            }
//            return paxWrapper
//        }
//
//        @get:Throws(Exception::class)
//        val instance: PaxWrapper?
//            get() {
//                checkNotNull(paxWrapper)
//                return paxWrapper
//            }
//    }
}