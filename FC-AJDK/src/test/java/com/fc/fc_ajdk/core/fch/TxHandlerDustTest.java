package com.fc.fc_ajdk.core.fch;

import com.fc.fc_ajdk.core.crypto.KeyTools;
import com.fc.fc_ajdk.data.fchData.Cash;
import com.fc.fc_ajdk.utils.FchUtils;
import com.fc.fc_ajdk.utils.Hex;

import org.bitcoinj.core.Transaction;
import org.bitcoinj.fch.FchMainNetwork;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * When an FCH TX gets a change output, as in Safe and Freer for Mac: signers that decide
 * differently build different transactions, and their multisig signatures don't combine.
 */
class TxHandlerDustTest {
    static final String FID = KeyTools.prikeyToFid(Hex.fromHex("11".repeat(32)));
    static final long IN = 1_000_000;
    /** One input, one payment, at 1 satoshi/byte: 10 + 141 + 34; the change adds 34. */
    static final long FEE = 185;
    static final long FEE_WITH_CHANGE = 219;

    static RawTxInfo pay(long value) {
        Cash input = new Cash();
        input.setOwner(FID);
        input.setBirthTxId("ab".repeat(32));
        input.setBirthIndex(0);
        input.setValue(IN);
        RawTxInfo info = new RawTxInfo();
        info.setSender(FID);
        info.setChangeTo(FID);
        info.setFeeRate(TxHandler.DEFAULT_FEE_RATE);
        info.setInputs(new ArrayList<>(List.of(input)));
        info.setOutputs(new ArrayList<>(List.of(new Cash(FID, FchUtils.satoshiToCoin(value)))));
        return info;
    }

    static void check(long value, long fee, boolean change) {
        assertEquals(fee, TxHandler.calcFee(pay(value)).fee());
        assertEquals(change, TxHandler.calcFee(pay(value)).change());
        Transaction tx = new TxHandler().createTx(pay(value), FchMainNetwork.MAINNETWORK);
        assertEquals(value, tx.getOutput(0).getValue().value);
        assertEquals(change ? 2 : 1, tx.getOutputs().size());
        if (change) assertEquals(IN - value - fee, tx.getOutput(1).getValue().value);
    }

    @Test
    void keepsChangeOfExactly546() {
        check(IN - FEE_WITH_CHANGE - 546, FEE_WITH_CHANGE, true);
    }

    @Test
    void changeThatCannotPayForItsOutputGoesToTheFee() {
        // 579 is left after the fee without change, but only 545 after paying for the output.
        check(IN - FEE_WITH_CHANGE - 545, FEE, false);
        check(IN - FEE - 546, FEE, false);
    }

    @Test
    void changeBelow546GoesToTheFee() {
        check(IN - FEE - 545, FEE, false);
    }
}
