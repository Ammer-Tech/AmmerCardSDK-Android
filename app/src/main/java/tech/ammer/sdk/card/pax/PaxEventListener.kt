package tech.ammer.sdk.card.pax


interface PaxEventListener {
    suspend fun cardAttached(iccWrapper: ReaderWrapper, paxInterfaceContact: PaxInterface) {}

    fun cardDetached(paxInterfaceContact: PaxInterface?)

    fun attach(paxWrapper: ApduCommandListener, paxInterfaceContact: PaxInterface) {}
}

interface ApduCommandListener {
    fun processCommand(buffer: ByteArray): ByteArray
}
