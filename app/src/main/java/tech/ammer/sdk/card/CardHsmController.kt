package tech.ammer.sdk.card

import android.nfc.tech.IsoDep
import android.util.Log
import org.bouncycastle.util.encoders.Hex
import tech.ammer.sdk.card.CardHsmController.Sha256Util.preComputeSha256Hash
import tech.ammer.sdk.card.apdu.CommandAPDU
import tech.ammer.sdk.card.apdu.ResponseAPDU
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Arrays


class CardHsmController(private val myPin: String) {
    private val CLA: Byte = 0x80.toByte()
    private val INS_ACTIVATE_CARD: Byte = 1
    private val INS_SIGN: Byte = 2
    private val INS_VALIDATE: Byte = 3
    private val INS_GET_PUB: Byte = 4
    private val INS_SET_NEW_PIN: Byte = 5
    private val INS_INIT_COLLECT: Byte = 6
    private val INS_COLLECT_FOR_SIGN: Byte = 7
    private val INS_COLLECT_SIGN: Byte = 8
    private val P1: Byte = 0.toByte()
    private val P2: Byte = 0.toByte()

    private var apdu: ByteArray = byteArrayOf()

    //    private val channel: CardChannel? = null

    private val myNewPin = byteArrayOf(0x01, 0x02, 0x01, 0x02, 0x09)
    private val badPin = byteArrayOf(0x0, 0x02, 0x01, 0x01, 0x05)
    private val signAlgo = "SHA1withRSA"
    private var aidByte = byteArrayOf()
    val appletId = "11:22:33:44:55:66:33:33"
    private var cardPubKey: PublicKey? = null

    init {
        initAids()
    }

    fun select(isoDep: IsoDep?): Boolean {
        val selectCommand = CommandAPDU(aidByte)
        val response = isoDep?.transceive(selectCommand.bytes)
        return isSuccess(response)
    }

    fun initAids() {
        aidByte = createAidBytes(appletId.replace(":", ""))
    }

    fun createAidBytes(aid: String): ByteArray {
        require(aid.isNotEmpty()) { "AID must not be null or empty" }
        val aidBytes = aid.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        require(aidBytes.size <= 16) {
            "AID must not exceed 16 bytes: ${aid.uppercase()}"
        }

        val command = ByteArray(5 + aidBytes.size + 1)
        command[0] = 0x00.toByte()         // CLA
        command[1] = 0xA4.toByte()         // INS (SELECT)
        command[2] = 0x04.toByte()         // P1 (Select by name)
        command[3] = 0x00.toByte()         // P2
        command[4] = aidBytes.size.toByte() // Lc
        System.arraycopy(aidBytes, 0, command, 5, aidBytes.size)
        command[command.lastIndex] = 0x00.toByte() // Le: no expectation

        return command
    }

    private fun pinGetBytes(pin: String): ByteArray {
        val pinBytes = ByteArray(pin.length)
        for (i in pin.indices) {
            pinBytes[i] = (pin[i].code - 48).toByte()
        }
        return pinBytes
    }

    fun signPayload(payload: ByteArray?, isoDep: IsoDep?): String {
        val securosysSamplePayload = preComputeSha256Hash(payload!!)
        val p = ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(securosysSamplePayload.size.toShort()).array()

        apdu = buildApduMessage(INS_INIT_COLLECT, p[0].toShort(), p[1].toShort())
        val responseAPDU = isoDep?.transceive(CommandAPDU(apdu).bytes)

        val step: Short = 64
        var i: Short = 0
        val fullBlocks: Int = securosysSamplePayload.size / step
        val noChunks = securosysSamplePayload.size % step === 0
        while (i < fullBlocks) {
            apdu = buildApduMessage(INS_COLLECT_FOR_SIGN, securosysSamplePayload.copyOfRange(i * step, (i + 1) * step))
            val response = isoDep?.transceive(CommandAPDU(apdu).bytes)
            i++
        }
        if (!noChunks) {
            apdu = buildApduMessage(INS_COLLECT_FOR_SIGN, securosysSamplePayload.copyOfRange(i * step, securosysSamplePayload.size))
            val response = isoDep?.transceive(CommandAPDU(apdu).bytes)
        }

        apdu = buildApduMessage(INS_VALIDATE, pinGetBytes(myPin))
        var response = isoDep?.transceive(CommandAPDU(apdu).bytes)
        Log.d("Nfc1", "${Hex.toHexString(response)}")

        apdu = buildApduMessage(INS_SIGN, 0.toShort())
        response = isoDep?.transceive(CommandAPDU(apdu).bytes)

        val sigarray: ByteArray? = collectChunkedMessageProd(INS_COLLECT_SIGN, apdu, isoDep)
        println("Done")
        val signature: Signature = Signature.getInstance("SHA256withRSA")
        signature.initVerify(cardPubKey)
        signature.update(payload)
        Log.d("Nfc23", "Verify: ${signature.verify(Arrays.copyOfRange(sigarray, 0, 256))}")
        return Hex.toHexString(sigarray)
    }

    fun isSuccess(response: ByteArray?): Boolean {
        return Hex.toHexString(response) == "9000"
    }

    fun buildApduMessage(instruction: Byte, P1: Short, P2: Short): ByteArray {
        //Prepare the array.
        val output = ByteArray(5)
        //Build the header
        output[0] = CLA
        output[1] = instruction
        output[2] = P1.toByte()
        output[3] = P2.toByte()
        //Set the length of the data field (there might be a better way to do this).
        return output
    }

    fun buildApduMessage(instruction: Byte, payload: ByteArray): ByteArray {
        val output = ByteArray(5 + payload.size + 1)
        //Build the header
        output[0] = CLA
        output[1] = instruction
        output[2] = P1
        output[3] = P2
        output[4] = payload.size.toByte()
        //Set the data field itself.
        if (payload.size != 0) {
            for (i in payload.indices) {
                output[5 + i] = payload[i]
            }
        }
        output[5 + payload.size] = 0x0
        //And finally add the last two symbols (the expected size of the return)
        //The Le field is not necessary as it turns out.
        //output[7 + payload.length] = 0x00;
        //output[7 + payload.length + 1] = 0x00;
        return output
    }

    fun collectChunkedMessageProd(instruction: Byte, ap2zu: ByteArray, channel: IsoDep?): ByteArray? {
        var apdu: ByteArray

        try {
            val fullResponse: MutableList<Byte?> = ArrayList()
            var code: Short = 24832
            var j = 0
            while (code.toInt() != -28672) {
                apdu = buildApduMessage(instruction, j.toShort())
                val res: ResponseAPDU = ResponseAPDU(channel?.transceive(CommandAPDU(apdu).bytes))
                val response = res.data
                val payload = response.copyOfRange(0, response.size)
                for (i in payload.indices) {
                    fullResponse.add(payload[i])
                }
                code = res.sW.toShort()
                j++
            }

            val array = ByteArray(fullResponse.size)
            for (i in fullResponse.indices) {
                array[i] = fullResponse.get(i)!!
            }
            return array
        } catch (e: java.lang.Exception) {
            e.printStackTrace()
            return null
        }
    }

    fun buildApduMessage(instruction: Byte, P1: Short): ByteArray {
        //Prepare the array.
        val output = ByteArray(5)
        //Build the header
        output[0] = CLA
        output[1] = instruction
        output[2] = P1.toByte()
        output[3] = P2
        //And finally add the last two symbols (the expected size of the return)
        //The Le field is not necessary as it turns out.
        //output[7 + payload.length] = 0x00;
        //output[7 + payload.length + 1] = 0x00;
        return output
    }

    @Throws(java.lang.Exception::class)
    fun activationCard(isoDep: IsoDep?) {
        apdu = buildApduMessage(INS_ACTIVATE_CARD, pinGetBytes(myPin))
        val responseAPDU = isoDep?.transceive(CommandAPDU(apdu).bytes)

        if (isSuccess(responseAPDU)) {
            Log.d("Nfc", "Get pub is Success")
        } else {
            Log.d("Nfc", "Error pub")
        }
    }

    fun getPublic(isoDep: IsoDep?): PublicKey? {
        //Extract the public keys
        val array = collectChunkedMessageProd(INS_GET_PUB, apdu, isoDep)
        Log.d("Nfc: ", "${Hex.toHexString(array)}")
        cardPubKey = RSAKeyUtil.getRSAPubKeyFromBytes(array!!)
        Log.d("pbk: ", Hex.toHexString(cardPubKey!!.encoded))

        return cardPubKey
    }

    fun changePin(newPin: String, isoDep: IsoDep?) {
        if (validate(myPin, isoDep))
            apdu = buildApduMessage(INS_SET_NEW_PIN, myNewPin)
    }

    fun validate(pin: String, isoDep: IsoDep?): Boolean {
        val pinB = pinGetBytes(pin)
        println("Pin: ${pinB.toList().toString()}")

        val command = buildApduMessage(INS_VALIDATE, pinB)
        val response = isoDep?.transceive(command)
        return isSuccess(response)
    }

    object RSAKeyUtil {
        private const val EXPONENT_OFFSET = 3

        fun getRSAPubKeyFromBytes(rawBytes: ByteArray): PublicKey? {
            return try {
                val modulus = BigInteger(1, rawBytes.copyOfRange(EXPONENT_OFFSET, rawBytes.size))
                val exponent = BigInteger(1, rawBytes.copyOfRange(0, EXPONENT_OFFSET))
                val spec = RSAPublicKeySpec(modulus, exponent)
                KeyFactory.getInstance("RSA").generatePublic(spec)
            } catch (e: java.lang.Exception) {
                e.printStackTrace()
                null
            }
        }
    }

    internal object Sha256Util {
        private val sha256Holder = ByteArray(256)
        private val SHA256_PREFIX = byteArrayOf(
            0x30.toByte(), 0x31.toByte(), 0x30.toByte(), 0x0d.toByte(),
            0x06.toByte(), 0x09.toByte(), 0x60.toByte(), 0x86.toByte(),
            0x48.toByte(), 0x01.toByte(), 0x65.toByte(), 0x03.toByte(),
            0x04.toByte(), 0x02.toByte(), 0x01.toByte(), 0x05.toByte(),
            0x00.toByte(), 0x04.toByte(), 0x20.toByte()
        )

        init {
            sha256Holder[0] = 0x00.toByte()
            sha256Holder[1] = 0x01.toByte()
            Arrays.fill(sha256Holder, 2, 204, 0xFF.toByte()) // fill with 0xFF
            sha256Holder[204] = 0x00.toByte()
            System.arraycopy(SHA256_PREFIX, 0, sha256Holder, 205, SHA256_PREFIX.size)
        }

        @Throws(Exception::class)
        fun preComputeSha256Hash(data: ByteArray): ByteArray {
            val output = ByteArray(256)
            System.arraycopy(sha256Holder, 0, output, 0, sha256Holder.size)
            val messageDigest = MessageDigest.getInstance("SHA-256")
            val hash = messageDigest.digest(data)
            System.arraycopy(hash, 0, output, 205 + SHA256_PREFIX.size, hash.size)
            return output
        }
    }
}