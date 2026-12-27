package io.github.sweetzonzi.machine_max.common.mech.energy;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class EnergyGridPaymentTest {
    private static class Store implements IEnergyStorage {
        float balance;
        Store(float balance) { this.balance = balance; }
        public float getStoredEnergy() { return balance; }
        public float getMaxStoredEnergy() { return 100; }
        public float getMaxChargeRate() { return 0; }
        public float getMaxDischargeRate() { return 0; }
        public void onEnergyStored(float delta) { balance += delta; }
        public float getPowerDemand() { return 0; }
        public void onPowerSupplied(float watts) {}
        public float getProductionCapacity() { return 0; }
        public void onPowerProduced(float watts) {}
    }

    @Test
    void noPartialWithdrawalEvenWhenBalanceSpansTwoBatteries() {
        var grid = new EnergyGrid();
        grid.registerConsumer(new Store(4));
        grid.registerConsumer(new Store(3));
        assertFalse(grid.tryPay(8));
        assertEquals(7, grid.getAvailableEnergy());
        assertTrue(grid.tryPay(6));
        assertEquals(1, grid.getAvailableEnergy());
        assertFalse(grid.tryPay(6));
        assertEquals(1, grid.getAvailableEnergy());
    }

    @Test
    void physicsStepAndTwoTubesCannotSpendTheSameCharge() throws Exception {
        var grid = new EnergyGrid();
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        grid.registerConsumer(new Store(10) {
            public float getMaxDischargeRate() { return 200; }
            public void onEnergyStored(float delta) {
                if (delta < 0 && resume.getCount() != 0) {
                    entered.countDown();
                    try {
                        assertTrue(resume.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                        throw new AssertionError(interrupted);
                    }
                }
                super.onEnergyStored(delta);
            }
        });
        grid.registerConsumer(new IEnergyConsumer() {
            public float getPowerDemand() { return 100; }
            public void onPowerSupplied(float watts) {}
        });
        try (var pool = Executors.newFixedThreadPool(2)) {
            var step = pool.submit(() -> grid.prePhysicsTick(20));
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertFalse(grid.tryPay(10));
            } finally {
                resume.countDown();
            }
            step.get();
            assertEquals(5, grid.getAvailableEnergy(), .0001);
            var a = pool.submit(() -> grid.tryPay(5));
            var b = pool.submit(() -> grid.tryPay(5));
            assertNotEquals(a.get(), b.get());
            assertEquals(0, grid.getAvailableEnergy());
        }
    }
}
