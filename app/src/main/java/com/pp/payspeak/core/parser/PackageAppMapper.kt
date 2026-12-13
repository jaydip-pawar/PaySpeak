package com.pp.payspeak.core.parser

import com.pp.payspeak.model.PaymentApp

object PackageAppMapper {
    private val map: List<Pair<String, PaymentApp>> = listOf(
        // Major Merchant & Consumer UPI Apps
        "net.one97.paytm.merchant" to PaymentApp.PAYTM_BUSINESS,
        "com.paytm.business" to PaymentApp.PAYTM_BUSINESS,
        "net.one97.paytm" to PaymentApp.PAYTM,
        "com.paytm" to PaymentApp.PAYTM,
        "com.google.android.apps.nbu.paisa.merchant" to PaymentApp.GOOGLE_PAY_BUSINESS,
        "com.google.android.apps.nbu.paisa.user" to PaymentApp.GOOGLE_PAY,
        "com.phonepe.app.business" to PaymentApp.PHONEPE_BUSINESS,
        "com.phonepe.business" to PaymentApp.PHONEPE_BUSINESS,
        "com.phonepe.app" to PaymentApp.PHONEPE,
        "com.bharatpe.app" to PaymentApp.BHARATPE,
        "com.bharatpe.merchant" to PaymentApp.BHARATPE,
        "com.postpe.app" to PaymentApp.BHARATPE,
        "in.org.npci.upiapp" to PaymentApp.BHIM,
        "money.super.payments" to PaymentApp.SUPER_MONEY,
        "com.dreamplug.androidapp" to PaymentApp.CRED,
        "com.cred.android" to PaymentApp.CRED,
        "in.amazon.mShop.android.shopping" to PaymentApp.AMAZON_PAY,
        "money.jupiter" to PaymentApp.JUPITER,
        "com.epifi.paisa" to PaymentApp.FI_MONEY,
        "in.gokiwi.kiwitpap" to PaymentApp.KIWI,
        "indwin.c3.shareapp" to PaymentApp.SLICE,
        "com.tatadigital.tcp" to PaymentApp.TATA_NEU,
        "com.mobikwik_new" to PaymentApp.MOBIKWIK,
        "com.freecharge.android" to PaymentApp.BANK_SMS,
        "com.myairtelapp" to PaymentApp.AIRTEL_THANKS,
        "com.whatsapp.w4b" to PaymentApp.WHATSAPP,
        "com.whatsapp" to PaymentApp.WHATSAPP,
        "com.fampay.in" to PaymentApp.FAMPAY,
        "com.naviapp" to PaymentApp.NAVI,
        "com.navi." to PaymentApp.NAVI,
        "com.popclub.android" to PaymentApp.BANK_SMS,
        "org.altruist.BajajExperia" to PaymentApp.BANK_SMS,
        "com.jio.myjio" to PaymentApp.BANK_SMS,
        "com.jio.bapp" to PaymentApp.BANK_SMS,
        "com.jio.jfs" to PaymentApp.BANK_SMS,
        "com.samsung.android.spay" to PaymentApp.BANK_SMS,
        "com.flipkart.android" to PaymentApp.BANK_SMS,
        // Indian Bank Apps (Top 5 mapped to named apps; remaining PSU/Private/SFB/PB mapped to BANK_SMS)
        "com.sbi.upi" to PaymentApp.SBI_PAY,
        "com.sbi.lotusintouch" to PaymentApp.SBI_PAY,
        "com.sbi.SBIFreedomPlus" to PaymentApp.SBI_PAY,
        "com.sbi.yono" to PaymentApp.SBI_PAY,
        "com.snapwork.hdfc" to PaymentApp.HDFC_BANK,
        "com.hdfcbank.payzapp" to PaymentApp.HDFC_BANK,
        "com.enstage.wibmo.hdfc" to PaymentApp.HDFC_BANK,
        "com.hdfcbank.smarthubvyapar" to PaymentApp.HDFC_BANK,
        "com.hdfc.smartHubVyapar" to PaymentApp.HDFC_BANK,
        "com.csam.icici.bank.imobile" to PaymentApp.ICICI_IMOBILE,
        "com.icicibank.pockets" to PaymentApp.ICICI_IMOBILE,
        "com.icicibank.eazypay" to PaymentApp.ICICI_IMOBILE,
        "com.icicibank.instabiz" to PaymentApp.ICICI_IMOBILE,
        "com.upi.axispay" to PaymentApp.AXIS_PAY,
        "com.axis.mobile" to PaymentApp.AXIS_PAY,
        "com.msf.kbank.mobile" to PaymentApp.KOTAK_BANK,
        "com.kotak811mobilebankingapp.instantsavings" to PaymentApp.KOTAK_BANK,
        "com.Version1" to PaymentApp.BANK_SMS,                   // PNB ONE
        "com.fss.pnbpsp" to PaymentApp.BANK_SMS,                 // BHIM PNB
        "com.bob.fe" to PaymentApp.BANK_SMS,                     // BOB
        "com.bankofbaroda.mconnect" to PaymentApp.BANK_SMS,      // bob World
        "com.bankofbaroda.upi" to PaymentApp.BANK_SMS,           // BHIM Baroda Pay
        "com.idfcfirstbank.optimus" to PaymentApp.BANK_SMS,      // IDFC FIRST
        "com.canarabank.mobility" to PaymentApp.BANK_SMS,        // Canara ai1
        "com.infrasoft.uboi" to PaymentApp.BANK_SMS,             // Union Bank Vyom
        "com.boi.ua.android" to PaymentApp.BANK_SMS,             // BOI Mobile Omni Neo
        "com.fss.boipsp" to PaymentApp.BANK_SMS,                 // BHIM BOI UPI
        "com.IndianBank.IndOASIS" to PaymentApp.BANK_SMS,        // Indian Bank IndOASIS
        "com.iob.mobile" to PaymentApp.BANK_SMS,                 // IOB Mobile
        "com.lcode.ucomobilebanking" to PaymentApp.BANK_SMS,     // UCO mBanking
        "com.kiya.mahamobileplus" to PaymentApp.BANK_SMS,        // Bank of Maharashtra
        "com.centralbank.centmobile" to PaymentApp.BANK_SMS,     // Central Bank
        "com.snapwork.IDBI" to PaymentApp.BANK_SMS,              // IDBI Go Mobile+
        "com.indusind.indie" to PaymentApp.BANK_SMS,             // IndusInd INDIE
        "com.fss.indus" to PaymentApp.BANK_SMS,                  // IndusMobile
        "in.irisbyyes.app" to PaymentApp.BANK_SMS,               // YES Bank IRIS
        "com.fedmobile" to PaymentApp.BANK_SMS,                  // Federal FedMobile
        "com.rblbank.mobank" to PaymentApp.BANK_SMS,             // RBL MoBank
        "com.ausmallfinancebank.amb" to PaymentApp.BANK_SMS,     // AU 0101
        "com.equitas.mobilebanking" to PaymentApp.BANK_SMS,      // Equitas Mobile
        "com.iexceed.appzillon.ippbMB" to PaymentApp.BANK_SMS    // IPPB Mobile
    )

    fun mapPackage(packageName: String): PaymentApp {
        return map.firstOrNull { packageName.startsWith(it.first) }?.second ?: PaymentApp.UNKNOWN
    }

    fun isSupported(packageName: String): Boolean = mapPackage(packageName) != PaymentApp.UNKNOWN

    fun primaryPackageFor(app: PaymentApp): String? {
        if (app == PaymentApp.BANK_SMS || app == PaymentApp.UNKNOWN) return null
        return map.firstOrNull { it.second == app }?.first
    }
}
