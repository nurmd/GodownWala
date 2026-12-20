package com.example.bhpos

import com.example.bhpos.data.repository.CementStockRepositoryImpl
import com.example.bhpos.domain.model.Product
import com.example.bhpos.domain.model.StockTransaction
import com.example.bhpos.domain.model.StockTransactionItem
import com.example.bhpos.domain.model.TransactionType
import com.example.bhpos.printer.EscPosSlipGenerator
import com.example.bhpos.printer.PrintOptions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CementStockRepositoryTest {

    private lateinit var repository: CementStockRepositoryImpl

    @Before
    fun setUp() {
        repository = CementStockRepositoryImpl()
        repository.setProducts(
            listOf(
                Product(
                    id = "ultratech_ppc",
                    name = "UltraTech Super PPC",
                    grade = "PPC",
                    weightPerBagKg = 50.0,
                    defaultRatePerBag = 380.0,
                    bayLocation = "Bay A1",
                    currentStockBags = 6200,
                    batchNo = "UT-24-OCT-01"
                ),
                Product(
                    id = "ambuja_kawach",
                    name = "Ambuja Kawach Water Proof",
                    grade = "Composite",
                    weightPerBagKg = 50.0,
                    defaultRatePerBag = 420.0,
                    bayLocation = "Bay B2",
                    currentStockBags = 4500,
                    batchNo = "AMB-24-SEP-19"
                ),
                Product(
                    id = "ambuja_opc",
                    name = "Ambuja OPC 53 Grade",
                    grade = "OPC 53",
                    weightPerBagKg = 50.0,
                    defaultRatePerBag = 390.0,
                    bayLocation = "Bay B1",
                    currentStockBags = 3000,
                    batchNo = "AMB-24-OCT-01"
                )
            )
        )
    }

    @Test
    fun testInitialProductsLoaded() = runBlocking {
        val products = repository.getProductsFlow().first()
        assertTrue("Products list should not be empty", products.isNotEmpty())
        val ultraTech = products.find { it.id == "ultratech_ppc" }
        assertNotNull("UltraTech PPC must exist in seed data", ultraTech)
        assertEquals(6200, ultraTech!!.currentStockBags)
    }

    @Test
    fun testTonnageCalculation() = runBlocking {
        val products = repository.getProductsFlow().first()
        val ultraTech = products.first { it.id == "ultratech_ppc" }
        // 6,200 bags * 50 kg / 1000 = 310.0 MT
        assertEquals(310.0, ultraTech.stockMetricTons, 0.001)
    }

    @Test
    fun testRecordDispatchSuccess() = runBlocking {
        val productsBefore = repository.getProductsFlow().first()
        val initialUltraTechStock = productsBefore.first { it.id == "ultratech_ppc" }.currentStockBags

        val dispatchBags = 200
        val tx = StockTransaction(
            id = "test_tx_1",
            slipNo = "GP-TEST-01",
            type = TransactionType.OUTWARD,
            timestamp = System.currentTimeMillis(),
            partyName = "Test Contractor Ltd.",
            vehicleNo = "MH-12-AB-1234",
            driverName = "Suresh",
            driverPhone = "+91 98000-11111",
            challanNo = "CH-001",
            ewbNo = "EWB-001",
            destinationSite = "Highway Flyover Site",
            totalBags = dispatchBags,
            totalMetricTons = (dispatchBags * 50.0) / 1000.0,
            totalAmount = dispatchBags * 380.0,
            items = listOf(
                StockTransactionItem(
                    productId = "ultratech_ppc",
                    productName = "UltraTech Super PPC",
                    quantityBags = dispatchBags,
                    metricTons = (dispatchBags * 50.0) / 1000.0,
                    ratePerBag = 380.0,
                    batchNo = "BATCH-01",
                    bayLocation = "Bay A1"
                )
            )
        )

        val result = repository.recordDispatch(tx)
        assertTrue("Dispatch should succeed", result.isSuccess)

        val productsAfter = repository.getProductsFlow().first()
        val updatedStock = productsAfter.first { it.id == "ultratech_ppc" }.currentStockBags
        assertEquals(initialUltraTechStock - dispatchBags, updatedStock)

        val recordedTx = repository.getTransactionBySlipNo("GP-TEST-01")
        assertNotNull("Recorded transaction must be retrievable", recordedTx)
        assertEquals(200, recordedTx!!.totalBags)
    }

    @Test
    fun testNegativeStockPrevention() = runBlocking {
        val products = repository.getProductsFlow().first()
        val ultraTech = products.first { it.id == "ultratech_ppc" }
        val excessiveBags = ultraTech.currentStockBags + 500

        val tx = StockTransaction(
            id = "test_tx_excessive",
            slipNo = "GP-EXCESSIVE",
            type = TransactionType.OUTWARD,
            timestamp = System.currentTimeMillis(),
            partyName = "Overdraft Contractor",
            vehicleNo = "MH-12-AB-9999",
            driverName = "Ramesh",
            driverPhone = "+91 98000-22222",
            challanNo = "CH-OVER",
            ewbNo = "EWB-OVER",
            destinationSite = "Unknown Site",
            totalBags = excessiveBags,
            totalMetricTons = (excessiveBags * 50.0) / 1000.0,
            totalAmount = excessiveBags * 380.0,
            items = listOf(
                StockTransactionItem(
                    productId = ultraTech.id,
                    productName = ultraTech.name,
                    quantityBags = excessiveBags,
                    metricTons = (excessiveBags * 50.0) / 1000.0,
                    ratePerBag = ultraTech.defaultRatePerBag,
                    batchNo = ultraTech.batchNo,
                    bayLocation = ultraTech.bayLocation
                )
            )
        )

        val result = repository.recordDispatch(tx)
        assertFalse("Dispatch must fail when quantity exceeds available stock", result.isSuccess)
        val productsAfter = repository.getProductsFlow().first()
        val stockAfter = productsAfter.first { it.id == "ultratech_ppc" }.currentStockBags
        assertEquals(ultraTech.currentStockBags, stockAfter) // stock unchanged on failure
    }

    @Test
    fun testStockInOperation() = runBlocking {
        val productsBefore = repository.getProductsFlow().first()
        val initialStock = productsBefore.first { it.id == "ambuja_opc" }.currentStockBags

        val addBags = 500
        val result = repository.recordStockIn("ambuja_opc", addBags, "AM-NEW-LOT", "Bay B1")
        assertTrue("Stock-in should succeed", result.isSuccess)

        val productsAfter = repository.getProductsFlow().first()
        val updatedStock = productsAfter.first { it.id == "ambuja_opc" }.currentStockBags
        assertEquals(initialStock + addBags, updatedStock)
    }

    @Test
    fun testEscPosSlipGeneratorFormatting() {
        val tx = StockTransaction(
            id = "tx_sample",
            slipNo = "GP-9485",
            type = TransactionType.OUTWARD,
            timestamp = 1729000000000L,
            partyName = "Vanguard Infra Projects Pvt Ltd",
            vehicleNo = "MH-12-QZ-4891",
            driverName = "Rameshwar",
            driverPhone = "+91 98234-11029",
            challanNo = "DC-2024-8841",
            ewbNo = "8921-4402-9912",
            destinationSite = "Metro Pillar 142 Site",
            totalBags = 300,
            totalMetricTons = 15.0,
            totalAmount = 114000.0,
            items = listOf(
                StockTransactionItem(
                    productId = "ultratech_ppc",
                    productName = "UltraTech PPC",
                    quantityBags = 300,
                    metricTons = 15.0,
                    ratePerBag = 380.0,
                    batchNo = "UT-24-OCT-03",
                    bayLocation = "Bay A3"
                )
            )
        )

        val slip80 = EscPosSlipGenerator.generatePreviewText(tx, 80)
        assertTrue(slip80.contains("GODOWN MANAGER"))
        assertTrue(slip80.contains("GP-9485"))
        assertTrue(slip80.contains("Vanguard Infra Projects Pvt Ltd"))
        assertTrue(slip80.contains("MH-12-QZ-4891"))
        assertTrue(slip80.contains("300 UNITS"))
        assertTrue(slip80.contains("15.00 MT"))

        // Customer mobile number check
        val txWithPhone = tx.copy(customerPhone = "+91 98765-43210")
        val slip80Phone = EscPosSlipGenerator.generatePreviewText(txWithPhone, 80)
        assertTrue(slip80Phone.contains("Cust Mob: +91 98765-43210"))

        val slip58 = EscPosSlipGenerator.generatePreviewText(tx, 58)
        assertTrue(slip58.contains("GP-9485"))
        assertTrue(slip58.contains("300 UNITS"))

        val slip58Phone = EscPosSlipGenerator.generatePreviewText(txWithPhone, 58)
        assertTrue(slip58Phone.contains("Cust Mob: +91 98765-43210"))

        val rawBytes = EscPosSlipGenerator.generateEscPosBytes(tx, 80)
        assertTrue("ESC/POS byte output must not be empty", rawBytes.isNotEmpty())
        assertEquals(0x1B.toByte(), rawBytes[0]) // ESC
        assertEquals(0x40.toByte(), rawBytes[1]) // @ (Initialize)
    }

    @Test
    fun testItemNameLargeWithCenteredQty() {
        val tx = StockTransaction(
            id = "tx_item_size",
            slipNo = "GP-7001",
            type = TransactionType.OUTWARD,
            timestamp = 1729000000000L,
            partyName = "Test Party",
            vehicleNo = "KA-01-AB-1234",
            driverName = "Ravi",
            driverPhone = "+91 90000-00000",
            challanNo = "DC-1",
            ewbNo = "EWB-1",
            destinationSite = "Site A",
            totalBags = 20,
            totalMetricTons = 5.0,
            totalAmount = 1000.0,
            items = listOf(
                StockTransactionItem(
                    productId = "p1",
                    productName = "UltraTech Super PPC Cement",
                    quantityBags = 20,
                    metricTons = 5.0,
                    ratePerBag = 50.0,
                    batchNo = "B-77",
                    bayLocation = "Bay A1"
                )
            )
        )

        // 80mm: qty sits centred at 0-based column 23 of the 48-col row; the long
        // name wraps before it; dashes lead from name to qty, none after the qty.
        val preview80 = EscPosSlipGenerator.generatePreviewText(tx, 80)
        val line80 = preview80.lines().first { it.contains("UltraTech") }
        assertEquals(48, line80.length)
        assertTrue(line80.startsWith("UltraTech Super PPC"))
        val qtyAt80 = line80.indexOf("20")
        assertEquals((48 - 2) / 2, qtyAt80)
        assertTrue("name and qty must be joined by a dashed leader", line80.substring(0, qtyAt80).contains("-"))
        assertEquals("no dashes or text may follow the qty", "", line80.substring(qtyAt80 + 2).trim())
        val mt80 = preview80.lines().first { it.contains("5.00MT") }
        assertEquals(48, mt80.length)
        assertTrue("MT must stay right-aligned at the far right", mt80.endsWith("5.00MT"))

        // 58mm: width 32 -> qty "20" centred at 0-based column 15.
        val preview58 = EscPosSlipGenerator.generatePreviewText(tx, 58)
        val line58 = preview58.lines().first { it.contains("UltraTech") }
        assertEquals(32, line58.length)
        assertTrue(line58.startsWith("UltraTech"))
        val qtyAt58 = line58.indexOf("20")
        assertEquals((32 - 2) / 2, qtyAt58)
        assertTrue("name and qty must be joined by a dashed leader", line58.substring(0, qtyAt58).contains("-"))
        assertEquals("no dashes or text may follow the qty", "", line58.substring(qtyAt58 + 2).trim())
        val mt58 = preview58.lines().first { it.contains("5.00MT") }
        assertEquals(32, mt58.length)
        assertTrue("MT must stay right-aligned at the far right", mt58.endsWith("5.00MT"))

        // Short real-world row: Dalmia + qty 1 on 58mm, centred with no trailing dashes.
        val dalmiaTx = tx.copy(
            totalBags = 1,
            totalMetricTons = 0.05,
            items = listOf(
                tx.items.first().copy(productName = "Dalmia", quantityBags = 1, metricTons = 0.05)
            )
        )
        val previewDalmia = EscPosSlipGenerator.generatePreviewText(dalmiaTx, 58)
        val dalmiaLine = previewDalmia.lines().first { it.contains("Dalmia") }
        assertEquals(32, dalmiaLine.length)
        assertEquals(15, dalmiaLine.indexOf("1")) // centred on 32 cols (0-based 15)
        assertEquals("Dalmia ------- 1", dalmiaLine.trimEnd())
        assertFalse("no dashes after the qty", dalmiaLine.substring(16).contains("-"))
        val dalmiaMt = previewDalmia.lines().first { it.contains("0.05MT") }
        assertEquals(32, dalmiaMt.length)
        assertTrue("MT must stay right-aligned at the far right", dalmiaMt.endsWith("0.05MT"))

        // ESC/POS: name + qty are tall (GS ! 0x01) on one row, then normal-size MT.
        // GS ! 0x10 (double width) must never be used: it wraps the qty column.
        val raw = String(EscPosSlipGenerator.generateEscPosBytes(tx, 80), Charsets.ISO_8859_1)
        val nameAt = raw.indexOf("UltraTech Super PPC")
        val qtyAt = raw.indexOf("20", nameAt)
        val nlAfterQty = raw.indexOf("\n", qtyAt)
        val mtAt = raw.indexOf("5.00MT")
        val tallAt = raw.lastIndexOf("\u001D\u0021\u0001", nameAt)
        assertTrue("double-width command GS ! 0x10 must not be emitted", raw.indexOf("\u001D\u0021\u0010") < 0)
        assertTrue("name must be preceded by GS ! 0x01 (tall)", tallAt in 0 until nameAt)
        assertTrue("qty must share the name line", qtyAt > nameAt && qtyAt < nlAfterQty)
        assertTrue("name and qty must be joined by a dashed leader", raw.substring(nameAt, qtyAt).contains("-"))
        assertTrue("no dashes after qty", !raw.substring(qtyAt + 2, nlAfterQty).contains("-"))
        val normalAt = raw.indexOf("\u001D\u0021\u0000", nlAfterQty)
        assertTrue("MT must switch to normal size after the tall line", normalAt in nlAfterQty until mtAt)
        assertTrue("MT must be on its own line", raw.indexOf('\n', mtAt) > mtAt)

        // 58mm physical layout after stripping control sequences
        val raw58 = String(EscPosSlipGenerator.generateEscPosBytes(tx, 58), Charsets.ISO_8859_1)
        val text58 = raw58.replace("\u001D\u0021\u0001", "").replace("\u001D\u0021\u0000", "")
            .replace("\u001B\u0045\u0001", "").replace("\u001B\u0045\u0000", "")
            .replace("\u001B\u0047\u0001", "").replace("\u001B\u0047\u0000", "")
        val itemLine58 = text58.lines().first { it.contains("UltraTech") }
        assertEquals(32, itemLine58.length)
        assertTrue(itemLine58.startsWith("UltraTech"))
        val qtyIdx58 = itemLine58.indexOf("20")
        assertEquals((32 - 2) / 2, qtyIdx58)
        assertTrue("name and qty must be joined by a dashed leader", itemLine58.substring(0, qtyIdx58).contains("-"))
        assertEquals("no dashes or text may follow the qty", "", itemLine58.substring(qtyIdx58 + 2).trim())
        val mtLine58 = text58.lines().first { it.contains("5.00MT") }
        assertEquals(32, mtLine58.length)
        assertTrue("MT must stay right-aligned at the far right", mtLine58.endsWith("5.00MT"))
    }

    @Test
    fun testSlipNumberUsesDatePlusIncrement() = runBlocking {
        val day = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 20, 10, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis

        // 20 Dec 2026 -> 261220-1, -2, -3 ...
        assertEquals("261220-1", repository.nextSlipNo(day))

        val stockIn = repository.recordStockIn("ultratech_ppc", 10, "B1", "Bay A1", day)
        assertTrue(stockIn.isSuccess)
        assertEquals("261220-1", stockIn.getOrNull())
        assertEquals("261220-2", repository.nextSlipNo(day))

        val slipNo = repository.nextSlipNo(day)
        assertEquals("261220-2", slipNo)
        val tx = StockTransaction(
            id = "test_tx_dated",
            slipNo = slipNo,
            type = TransactionType.OUTWARD,
            timestamp = day,
            partyName = "Dated Party",
            vehicleNo = "MH-12-AB-1234",
            driverName = "Suresh",
            driverPhone = "+91 98000-11111",
            challanNo = "CH-002",
            ewbNo = "EWB-002",
            destinationSite = "Site B",
            totalBags = 5,
            totalMetricTons = 0.25,
            totalAmount = 1900.0,
            items = listOf(
                StockTransactionItem(
                    productId = "ultratech_ppc",
                    productName = "UltraTech Super PPC",
                    quantityBags = 5,
                    metricTons = 0.25,
                    ratePerBag = 380.0,
                    batchNo = "UT-24-OCT-01",
                    bayLocation = "Bay A1"
                )
            )
        )
        assertTrue(repository.recordDispatch(tx).isSuccess)
        assertEquals("261220-3", repository.nextSlipNo(day))

        // A new day starts again from 1
        val nextDay = day + 24L * 60 * 60 * 1000
        assertEquals("261221-1", repository.nextSlipNo(nextDay))
    }

    @Test
    fun testBluetoothTestSlipGeneration() {
        val printerName = "POS-80C Mobile Thermal"
        val mac = "66:32:B1:84:DE:09"

        val text80 = EscPosSlipGenerator.generateTestSlipText(printerName, mac, 80)
        assertTrue(text80.contains("BLUETOOTH PRINTER TEST"))
        assertTrue(text80.contains(printerName))
        assertTrue(text80.contains(mac))
        assertTrue(text80.contains("COMMUNICATION: VERIFIED"))


        val text58 = EscPosSlipGenerator.generateTestSlipText(printerName, mac, 58)
        assertTrue(text58.contains("BLUETOOTH PRINTER TEST"))
        assertTrue(text58.contains(mac))

        val testBytes = EscPosSlipGenerator.generateTestSlipBytes(printerName, mac, 80)
        assertTrue("Test slip bytes must not be empty", testBytes.isNotEmpty())
        assertEquals(0x1B.toByte(), testBytes[0]) // ESC
        assertEquals(0x40.toByte(), testBytes[1]) // @
    }

    @Test
    fun testPrintOptionsJsonParsing() {
        val defaultOptions = PrintOptions.fromJson(null)
        assertTrue(defaultOptions.showHeader)
        assertTrue(defaultOptions.showAmount)
        assertTrue(defaultOptions.showBatchBay)

        val json = """{"showHeader":false,"showAmount":false,"showBatchBay":false,"showSignatures":true}"""
        val parsed = PrintOptions.fromJson(json)
        assertFalse(parsed.showHeader)
        assertFalse(parsed.showAmount)
        assertFalse(parsed.showBatchBay)
        assertTrue(parsed.showSignatures)
        assertTrue(parsed.showCustomer) // default true if missing
    }

    @Test
    fun testEscPosSlipGeneratorWithCustomOptions() {
        val tx = StockTransaction(
            id = "tx_custom_01",
            slipNo = "GP-CUSTOM-01",
            type = TransactionType.OUTWARD,
            partyName = "Skyline Towers Ltd",
            vehicleNo = "MH-14-ZZ-9999",
            driverName = "Rajesh Verma",
            driverPhone = "9988776655",
            destinationSite = "Phase 2 Sky High",
            challanNo = "DC-5555",
            ewbNo = "EWB-112233445566",
            items = listOf(
                StockTransactionItem(
                    productId = "ultratech_ppc",
                    productName = "UltraTech PPC Cement 50kg",
                    batchNo = "B26-09-01",
                    bayLocation = "BAY-02",
                    quantityBags = 100,
                    metricTons = 5.0,
                    ratePerBag = 380.0
                )
            ),
            totalBags = 100,
            totalMetricTons = 5.0,
            totalAmount = 38000.0,
            timestamp = 1726567200000L
        )

        // All fields enabled
        val allSlip = EscPosSlipGenerator.generatePreviewText(tx, 80, PrintOptions())
        assertTrue(allSlip.contains("GODOWN MANAGER"))
        assertTrue(allSlip.contains("TOTAL VALUE:"))
        assertTrue(allSlip.contains("INR 38000.00"))
        assertTrue(allSlip.contains("QR CODE VERIFICATION"))
        assertTrue(allSlip.contains("Driver Signature"))

        // Driver Pass preset: Conceals amount and batch
        val driverPassOptions = PrintOptions(
            showHeader = true,
            showSlipMeta = true,
            showCustomer = true,
            showSite = true,
            showTransport = true,
            showChallanEwb = true,
            showBatchBay = false,
            showAmount = false,
            showQrVerification = true,
            showSignatures = true
        )
        val driverSlip = EscPosSlipGenerator.generatePreviewText(tx, 80, driverPassOptions)
        assertTrue(driverSlip.contains("GODOWN MANAGER"))
        assertTrue(driverSlip.contains("Skyline Towers Ltd"))
        assertFalse("Driver pass must not contain price", driverSlip.contains("TOTAL VALUE:"))
        assertFalse("Driver pass must not contain price amount", driverSlip.contains("38000"))
        assertTrue(driverSlip.contains("TOTAL QUANTITY:"))
        assertTrue(driverSlip.contains("100 UNITS"))
        assertTrue(driverSlip.contains("5.00 MT"))

        // EscPos bytes generation with driver pass options
        val rawBytes = EscPosSlipGenerator.generateEscPosBytes(tx, 80, driverPassOptions)
        val rawText = String(rawBytes, Charsets.US_ASCII)
        assertFalse(rawText.contains("TOTAL VALUE:"))
        assertTrue(rawText.contains("TOTAL QUANTITY:"))
    }
}

