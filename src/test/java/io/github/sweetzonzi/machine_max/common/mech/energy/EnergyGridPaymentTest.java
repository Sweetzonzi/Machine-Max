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
    void cancelledPrepaymentsKeepRefundSpaceUntilDelivery() {
        var grid = new EnergyGrid();
        var cell = new Store(80) {
            @Override public float getMaxChargeRate() { return 10000; }
        };
        grid.registerConsumer(cell);
        grid.registerProducer(new IEnergyProducer() {
            public float getProductionCapacity() { return 10000; }
            public void onPowerProduced(float watts) { assertEquals(1000, watts); }
        });
        var a = new EnergyGrid.Prepayment();
        var b = new EnergyGrid.Prepayment();
        assertTrue(grid.tryPayPhysics(30, a));
        assertTrue(grid.tryPayPhysics(40, b));
        assertEquals(10, grid.addEnergy(10));
        grid.prePhysicsTick(100);
        assertEquals(30, cell.balance);
        a.settle(false);
        a.settle(false);
        assertEquals(60, cell.balance);
        assertEquals(0, grid.addEnergy(100));
        b.settle(true);
        assertEquals(40, grid.addEnergy(100));
        assertEquals(100, cell.balance);
    }

    @Test
    void pulseOnlyDevicesDoNotEnterContinuousSettlement() {
        var grid = new EnergyGrid();
        var cell = new Store(10);
        grid.registerConsumer(cell);
        grid.registerConsumer(new IEnergyConsumer() {
            @Override public boolean requiresPowerConnection() { return false; }
            @Override public float getPowerDemand() { throw new AssertionError("不应查询持续需求"); }
            @Override public void onPowerSupplied(float watts) { fail("不应分配持续供电"); }
        });
        assertTrue(grid.tryPayPhysics(7));
        grid.prePhysicsTick(100);
        assertEquals(3, cell.balance);
        assertFalse(grid.tryPayPhysics(4));
    }

    @Test
    void tractionSharesTheRemainingPowerAndReturnsUnusedEnergyToItsOriginalBattery() {
        var grid = new EnergyGrid();
        var cell = new Store(60) {
            public float getMaxDischargeRate() { return 300; }
            public float getMaxChargeRate() { return 20; }
        };
        grid.registerConsumer(cell);
        grid.registerConsumer(new IEnergyConsumer() {
            public float getPowerDemand() { return 100; }
            public void onPowerSupplied(float watts) { assertEquals(100, watts); }
        });
        grid.prePhysicsTick(10);
        grid.requestTraction(100);
        grid.requestTraction(300);
        grid.reserveTraction(.1);
        assertEquals(.5, grid.tractionRatio(), 1e-6);
        assertFalse(grid.tryPay(31));
        assertEquals(0, grid.useTraction(4));
        assertEquals(0, grid.useTraction(10));
        assertEquals(0, grid.useTraction(-12));
        grid.unregisterConsumer(cell);
        var later = new Store(50);
        grid.registerConsumer(later);
        grid.settleTraction(.1);
        assertEquals(38, cell.balance, 1e-5); // 60 - 10 常规 - 14 牵引 + 2 限流回充
        assertEquals(50, later.balance);
    }

    @Test
    void abortedSolveRefundsAllAndInsufficientChargeIsReported() {
        var grid = new EnergyGrid();
        var cell = new Store(3) {
            public float getMaxDischargeRate() { return 500; }
        };
        grid.registerConsumer(cell);
        grid.prePhysicsTick(100);
        grid.requestTraction(1000);
        grid.reserveTraction(.01);
        assertEquals(.3, grid.tractionRatio(), 1e-6);
        grid.settleTraction(.01);
        assertEquals(3, cell.balance);
        grid.prePhysicsTick(100);
        grid.requestTraction(1000);
        grid.reserveTraction(.01);
        assertEquals(2, grid.useTraction(5), 1e-6);
        grid.settleTraction(.01);
        assertEquals(0, cell.balance);
        grid.prePhysicsTick(100);
        grid.requestTraction(1000);
        grid.reserveTraction(.01);
        assertEquals(0, grid.tractionRatio());
        grid.settleTraction(.01);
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
    @Test
    void physicsPaymentWaitsForCurrentWriterAndChecksAllCells() throws Exception {
        var grid = new EnergyGrid();
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        grid.registerConsumer(new Store(8) {
            @Override
            public void onEnergyStored(float delta) {
                entered.countDown();
                try {
                    assertTrue(resume.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException ex) {
                    throw new AssertionError(ex);
                }
                super.onEnergyStored(delta);
            }
        });
        grid.registerConsumer(new Store(4));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var main = pool.submit(() -> grid.tryPay(5));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var started = new CountDownLatch(1);
            var physics = pool.submit(() -> {
                started.countDown();
                return grid.tryPayPhysics(7);
            });
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertThrows(java.util.concurrent.TimeoutException.class, () -> physics.get(100, TimeUnit.MILLISECONDS));
            } finally {
                resume.countDown();
            }
            assertTrue(main.get(5, TimeUnit.SECONDS));
            assertTrue(physics.get(5, TimeUnit.SECONDS));
            assertEquals(0, grid.getAvailableEnergy());
            assertFalse(grid.tryPayPhysics(1));
            assertTrue(grid.tryPayPhysics(0));
            assertFalse(grid.tryPayPhysics(Float.NaN));
        }
    }

    @Test
    void continuousSupplyMatchesDebitsEvenWithAlmostEmptyCells() {
        for (int expected : new int[]{50, 100}) {
            var grid = new EnergyGrid();
            var left = new Store(expected * .02f) {
                public float getMaxDischargeRate() { return 200; }
            };
            var right = new Store(expected * .08f) {
                public float getMaxDischargeRate() { return 200; }
            };
            grid.registerConsumer(left);
            grid.registerConsumer(right);
            grid.registerConsumer(new IEnergyConsumer() {
                public float getPowerDemand() { return 100; }
                public void onPowerSupplied(float watts) { assertEquals(expected, watts, 1e-5); }
            });
            grid.prePhysicsTick(10);
            assertEquals(0, left.balance, 1e-5);
            assertEquals(0, right.balance, 1e-5);
            assertEquals(expected, grid.getTotalConsumption(), 1e-5);
        }
    }
}
