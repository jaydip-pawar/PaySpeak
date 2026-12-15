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
        "com.mobikwik.business" to PaymentApp.MOBIKWIK,
        "com.mobikwik_new" to PaymentApp.MOBIKWIK,
        "com.freecharge.android" to PaymentApp.BANK_SMS,
        "com.myairtelapp" to PaymentApp.AIRTEL_THANKS,
        "com.airtel.merchant" to PaymentApp.AIRTEL_THANKS,
        "com.whatsapp.w4b" to PaymentApp.WHATSAPP,
        "com.whatsapp" to PaymentApp.WHATSAPP,
        "com.fampay.in" to PaymentApp.FAMPAY,
        "com.naviapp" to PaymentApp.NAVI,
        "com.navi." to PaymentApp.NAVI,
        // Verified 2025/2026 NPCI UPI TPAPs & Merchant / Wallet Apps (announced cleanly without garbled names)
        "com.nextbillion.groww" to PaymentApp.BANK_SMS,          // Groww UPI
        "com.popclub.android" to PaymentApp.BANK_SMS,            // POP UPI
        "org.altruist.BajajExperia" to PaymentApp.BANK_SMS,      // Bajaj Finserv / Bajaj Pay
        "in.bajajfinservmarkets.app" to PaymentApp.BANK_SMS,     // Bajaj Markets
        "com.jio.myjio" to PaymentApp.BANK_SMS,                  // MyJio / JioPay
        "com.jiopay.business" to PaymentApp.BANK_SMS,            // JioPay Business (Play-verified)
        "com.jio.bapp" to PaymentApp.BANK_SMS,                   // JioPay Business legacy
        "in.jfs.jiofinance" to PaymentApp.BANK_SMS,              // JioFinance (Play-verified)
        "com.jio.jfs" to PaymentApp.BANK_SMS,                    // JioFinance legacy
        "com.jio.jiomoney" to PaymentApp.BANK_SMS,               // JioMoney
        "com.samsung.android.spay" to PaymentApp.BANK_SMS,       // Samsung Wallet
        "com.flipkart.android" to PaymentApp.BANK_SMS,           // Flipkart UPI
        "com.shriram.one" to PaymentApp.BANK_SMS,                // Shriram One
        "com.svs.shriramcity" to PaymentApp.BANK_SMS,            // Shriram Finance
        "com.whizdm.moneyview.loans" to PaymentApp.BANK_SMS,     // MoneyView UPI
        "com.kreditpe.android.app" to PaymentApp.BANK_SMS,       // Kredit.pe
        "com.moneytap.bnpl.app" to PaymentApp.BANK_SMS,          // Freo Pay
        "com.moneytap.credit.card.app" to PaymentApp.BANK_SMS,   // Freo
        "com.salaryse.android" to PaymentApp.BANK_SMS,           // SalarySe
        "com.yield.curie_money" to PaymentApp.BANK_SMS,          // Curie Money
        "in.magnetapp" to PaymentApp.BANK_SMS,                   // ZET UPI
        "cards.scapia.android" to PaymentApp.BANK_SMS,           // Scapia
        "com.snapmint.customerapp" to PaymentApp.BANK_SMS,       // Snapmint
        "com.lxme" to PaymentApp.BANK_SMS,                       // Lxme
        "com.eroute.omnicard" to PaymentApp.BANK_SMS,            // OmniCard
        "com.mswipe.mswipeppiwallet" to PaymentApp.BANK_SMS,     // CTRLPay (Mswipe)
        "com.paypointz.wallet" to PaymentApp.BANK_SMS,           // DigiKhata / PayPoint
        "com.npst.timepay.society" to PaymentApp.BANK_SMS,       // TimePay
        "com.indmoney" to PaymentApp.BANK_SMS,                   // INDmoney
        "com.fpl.onecard" to PaymentApp.BANK_SMS,                // OneCard
        "com.goniyo.app" to PaymentApp.BANK_SMS,                 // Niyo Global
        "com.herofincorp.customerapp" to PaymentApp.BANK_SMS,    // Hero FinCorp UPI
        "com.cheq.retail" to PaymentApp.BANK_SMS,                // CheQ
        "in.zagg.money" to PaymentApp.BANK_SMS,                  // Rio (zagg.money)
        "com.vaibhavkalpe.android.khatabook" to PaymentApp.BANK_SMS, // Khatabook
        "com.razorpay.payments.app" to PaymentApp.BANK_SMS,      // Razorpay POS / Payments
        "co.tide.tideplatform.in" to PaymentApp.BANK_SMS,        // Tide India
        "com.pinelabs.fave" to PaymentApp.BANK_SMS,              // Pine Labs Fave
        "com.ultracash.payment.customer" to PaymentApp.BANK_SMS, // Ultracash
        "com.atyati.tvamapp" to PaymentApp.BANK_SMS,             // Tvam
        "ai.wizely.android" to PaymentApp.BANK_SMS,              // Wizely
        // Indian Bank Apps (Top 5 mapped to named apps; remaining PSU/Private/SFB/PB/Foreign/UCB mapped to BANK_SMS)
        "com.sbi.upi" to PaymentApp.SBI_PAY,
        "com.sbi.lotusintouch" to PaymentApp.SBI_PAY,
        "com.sbi.SBIFreedomPlus" to PaymentApp.SBI_PAY,
        "com.sbi.yono" to PaymentApp.SBI_PAY,
        "com.hdfcbank.android.now" to PaymentApp.HDFC_BANK,      // New HDFC Bank App (Play-verified)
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
        "com.kotak.bank.mobile" to PaymentApp.KOTAK_BANK,        // New Kotak Bank App (Play-verified)
        "com.msf.kbank.mobile" to PaymentApp.KOTAK_BANK,
        "com.kotak811mobilebankingapp.instantsavings" to PaymentApp.KOTAK_BANK,
        "com.olive.kotak.upi" to PaymentApp.KOTAK_BANK,
        "com.Version1" to PaymentApp.BANK_SMS,                   // PNB ONE
        "com.fss.pnbpsp" to PaymentApp.BANK_SMS,                 // BHIM PNB
        "com.mgs.pnbupi" to PaymentApp.BANK_SMS,                 // PNB UPI
        "com.bob.fe" to PaymentApp.BANK_SMS,                     // BOB
        "com.bankofbaroda.mconnect" to PaymentApp.BANK_SMS,      // bob World
        "com.bankofbaroda.upi" to PaymentApp.BANK_SMS,           // BHIM Baroda Pay
        "com.idfcfirstbank.optimus" to PaymentApp.BANK_SMS,      // IDFC FIRST
        "com.fss.idfcpsp" to PaymentApp.BANK_SMS,                // BHIM IDFC
        "com.canarabank.mobility" to PaymentApp.BANK_SMS,        // Canara ai1
        "com.infrasoft.uboi" to PaymentApp.BANK_SMS,             // Union Bank Vyom
        "com.boi.ua.android" to PaymentApp.BANK_SMS,             // BOI Mobile Omni Neo
        "com.fss.boipsp" to PaymentApp.BANK_SMS,                 // BHIM BOI UPI
        "com.IndianBank.IndOASIS" to PaymentApp.BANK_SMS,        // Indian Bank IndOASIS
        "com.iob.mobile" to PaymentApp.BANK_SMS,                 // IOB Mobile
        "com.euronet.iobupi" to PaymentApp.BANK_SMS,             // BHIM IOB
        "com.lcode.ucomobilebanking" to PaymentApp.BANK_SMS,     // UCO mBanking
        "com.lcode.ucoupi" to PaymentApp.BANK_SMS,               // BHIM UCO
        "com.kiya.mahamobileplus" to PaymentApp.BANK_SMS,        // Bank of Maharashtra
        "com.centralbank.centmobile" to PaymentApp.BANK_SMS,     // Central Bank
        "com.infrasofttech.CentralBank" to PaymentApp.BANK_SMS,  // Central Bank alternate
        "com.psb.unic" to PaymentApp.BANK_SMS,                   // Punjab & Sind Bank UnIC
        "com.snapwork.IDBI" to PaymentApp.BANK_SMS,              // IDBI Go Mobile+
        "com.indusind.indie" to PaymentApp.BANK_SMS,             // IndusInd INDIE
        "com.fss.indus" to PaymentApp.BANK_SMS,                  // IndusMobile
        "com.mgs.induspsp" to PaymentApp.BANK_SMS,               // BHIM IndusPay
        "in.irisbyyes.app" to PaymentApp.BANK_SMS,               // YES Bank IRIS
        "com.YesBank" to PaymentApp.BANK_SMS,                    // YES Mobile
        "com.mgs.yesmerchantnative.prod" to PaymentApp.BANK_SMS, // YES Merchant
        "com.fedmobile" to PaymentApp.BANK_SMS,                  // Federal FedMobile
        "com.upi.federalbank.org.lotza" to PaymentApp.BANK_SMS,  // Federal Lotza
        "com.rblbank.mobank" to PaymentApp.BANK_SMS,             // RBL MoBank
        "com.bandhan.mbandhan" to PaymentApp.BANK_SMS,           // Bandhan mBandhan
        "com.SIBMobile" to PaymentApp.BANK_SMS,                  // South Indian Bank Mirror+
        "com.southindianbank.mbanking" to PaymentApp.BANK_SMS,   // SIB Mobile
        "com.karnatakabank.kblplus" to PaymentApp.BANK_SMS,      // Karnataka Bank KBL Plus
        "com.kvb.dlite" to PaymentApp.BANK_SMS,                  // KVB DLite
        "com.kvb.mobilebanking" to PaymentApp.BANK_SMS,          // KVB Mobile
        "com.mycompany.kvb" to PaymentApp.BANK_SMS,              // KVB UPI
        "com.cityunionbank.mobile" to PaymentApp.BANK_SMS,       // City Union Bank
        "com.cub.corporate" to PaymentApp.BANK_SMS,              // CUB Corporate
        "com.lcode.csbupi" to PaymentApp.BANK_SMS,               // CSB Bank UPI
        "com.olive.dcb.upi" to PaymentApp.BANK_SMS,              // DCB Bank UPI
        "com.tmb.mbank" to PaymentApp.BANK_SMS,                  // Tamilnad Mercantile Bank
        "com.dhanlaxmi.dhanmob" to PaymentApp.BANK_SMS,          // Dhanlaxmi DhanSmart
        "com.lcode.jkbmpay" to PaymentApp.BANK_SMS,              // J&K Bank mPay
        "com.fss.jnkpsp" to PaymentApp.BANK_SMS,                 // J&K UPI
        // All 11 Small Finance Banks & Payments Banks
        "com.ausmallfinancebank.amb" to PaymentApp.BANK_SMS,     // AU 0101
        "com.equitas.mobilebanking" to PaymentApp.BANK_SMS,      // Equitas Mobile
        "com.equitas.elevate" to PaymentApp.BANK_SMS,            // Equitas Elevate
        "com.ujjivan.mobilebanking" to PaymentApp.BANK_SMS,      // Ujjivan SFB
        "com.esaf.mobileBanking" to PaymentApp.BANK_SMS,         // ESAF SFB
        "com.jana.mobilebanking" to PaymentApp.BANK_SMS,         // Jana SFB
        "com.utkarsh.mobile" to PaymentApp.BANK_SMS,             // Utkarsh SFB
        "com.suryoday.MB" to PaymentApp.BANK_SMS,                // Suryoday SFB
        "com.unity.bank" to PaymentApp.BANK_SMS,                 // Unity SFB
        "com.capitalbank.mobile" to PaymentApp.BANK_SMS,         // Capital SFB
        "com.shivalik.mobile" to PaymentApp.BANK_SMS,            // Shivalik SFB
        "com.iexceed.appzillon.ippbMB" to PaymentApp.BANK_SMS,   // IPPB Mobile
        "com.fss.ippbpsp" to PaymentApp.BANK_SMS,                // DakPay
        "com.finopaytech.bpayfino" to PaymentApp.BANK_SMS,       // FinoPay
        "com.nsdl.mbank" to PaymentApp.BANK_SMS,                 // NSDL Jiffy
        // Foreign Retail & Top Urban Co-operative Banks
        "com.dbs.in.digitalbank" to PaymentApp.BANK_SMS,         // DBS digibank
        "com.sc.mobile.in" to PaymentApp.BANK_SMS,               // Standard Chartered
        "in.hsbc.hsbcindia" to PaymentApp.BANK_SMS,              // HSBC India
        "com.db.mybankindia" to PaymentApp.BANK_SMS,             // Deutsche Bank India
        "com.saraswatbank.retailbanking" to PaymentApp.BANK_SMS, // Saraswat Bank
        "com.cosmos.mobilebanking" to PaymentApp.BANK_SMS,       // Cosmos Bank
        "com.svcmobile.main" to PaymentApp.BANK_SMS,             // SVC Bank
        "com.tjsb.smart" to PaymentApp.BANK_SMS,                 // TJSB Sahakari
        "com.abhyudayabank.mobile" to PaymentApp.BANK_SMS,       // Abhyudaya Bank
        "com.nkgsb.quickmobil" to PaymentApp.BANK_SMS,           // NKGSB Co-op
        "io.ionic.Mehsana" to PaymentApp.BANK_SMS                // Mehsana Urban Co-op
    )

    fun mapPackage(packageName: String): PaymentApp {
        return map.firstOrNull { (prefix, _) ->
            if (prefix.endsWith('.')) {
                packageName.startsWith(prefix)
            } else {
                packageName == prefix || packageName.startsWith("$prefix.")
            }
        }?.second ?: PaymentApp.UNKNOWN
    }

    fun isSupported(packageName: String): Boolean = mapPackage(packageName) != PaymentApp.UNKNOWN

    fun primaryPackageFor(app: PaymentApp): String? {
        if (app == PaymentApp.BANK_SMS || app == PaymentApp.UNKNOWN) return null
        return map.firstOrNull { it.second == app }?.first
    }
}
