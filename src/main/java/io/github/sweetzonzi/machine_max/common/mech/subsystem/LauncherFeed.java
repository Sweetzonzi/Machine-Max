package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBeltSpec;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;

import java.util.*;

/** 每管一份。拓扑决定可达路径，只有显式选弹能改写已有目标。 */
final class LauncherFeed {
    private final LauncherSubsystem tube;
    final LoaderRoster loaders;
    private final List<IAmmoTransporter> transporters = new ArrayList<>();
    private final List<IAmmoSupplier> providers = new ArrayList<>();
    private List<AmmoPath> paths;
    AmmoBeltSpec target;
    AmmoPath route;
    ReloadJob job;
    boolean locked;
    private int round;
    private boolean failed;
    private WeaponControllerSubsystem winner;
    private AmmoBeltSpec selection;
    private int priority, channel;

    LauncherFeed(LauncherSubsystem tube) {
        this.tube = tube;
        loaders = new LoaderRoster(tube, tube.attr.loaderDiscoveryTargets, tube.attr.loaderTimeMultipliers);
    }

    void invalidate() {
        transporters.clear();
        providers.clear();
        paths = null;
        winner = null;
        selection = null;
    }

    void add(IAmmoTransporter loader) {
        if (!transporters.contains(loader)) transporters.add(loader);
        paths = null;
    }

    void add(IAmmoSupplier provider) {
        if (!providers.contains(provider)) providers.add(provider);
        paths = null;
    }

    /** 在所有端点完成发现后第一次读取时生成。相同代价沿用已选路径。 */
    List<AmmoPath> routes() {
        if (paths != null) return paths;
        Set<AmmoPath> found = new LinkedHashSet<>();
        if (tube.getHumanReloadTimeTicks() > 0)
            for (var provider : providers) found.add(new AmmoPath(loaders, provider));
        for (var loader : transporters)
            for (var provider : loader.getFeedSources())
                if (provider != null) found.add(new AmmoPath(loader, provider));
        paths = found.stream().sorted(Comparator.comparing((AmmoPath p) -> AmmoRef.ofTransporter(p.transporter()))
                .thenComparing(p -> AmmoRef.ofProvider(p.provider()))).toList();
        return paths;
    }

    private boolean matches(AmmoPath path, AmmoBeltSpec spec) {
        var belt = path.provider().getDeliverySpec();
        return belt != null && spec.equals(belt.spec());
    }

    LauncherAmmo.Display display(AmmoBeltSpec spec) {
        if (spec == null) return LauncherAmmo.Display.EMPTY;
        for (var path : routes()) if (matches(path, spec)) {
            var ref = AmmoRef.ofProvider(path.provider());
            if (!ref.isNone()) return new LauncherAmmo.Display(ref);
        }
        return LauncherAmmo.Display.detached(spec);
    }

    void offer(WeaponControllerSubsystem station, String input, int rank, AmmoBeltSpec spec) {
        int tier = tube.attr.staticAttribute.getControlInputs().indexOf(input);
        if (tier < 0 || winner != null && (rank < priority || rank == priority &&
                (tier > channel || tier == channel && ISignalSender.compareSenders(station, winner) >= 0))) return;
        for (var path : routes()) {
            if (!matches(path, spec) || !tube.canAcceptBelt(path.provider().getDeliverySpec())) continue;
            priority = rank;
            channel = tier;
            winner = station;
            selection = spec;
            return;
        }
    }

    void prepare() {
        failed = false;
        var belt = tube.ammo.loadedBelt;
        if (selection != null) target = selection;
        winner = null;
        selection = null;
        if (target == null) {
            if (belt != null) target = belt.spec();
            else for (var path : routes()) {
                var def = path.provider().getDeliverySpec();
                if (def != null && tube.canAcceptBelt(def) && (target == null || def.spec().compareTo(target) < 0))
                    target = def.spec();
            }
        }
        if (route != null && (!routes().contains(route) || !matches(route, target))) {
            finish();
            route = null;
        }
        if (!tube.isActive() || tube.isDestroyed()) {
            finish();
            return;
        }
        if (belt != null && belt.hasRecharge() && !locked && belt.spec().equals(target))
            belt.tickRecharge(this::pay);
        if (!locked) tube.ammo.refillChamberFromBelt();
        boolean starting = job == null;
        if (starting) accept();
        if (job != null) advance(starting);
    }

    private boolean pay(float cost) {
        var grid = tube.getOwner().getEnergyGrid();
        return grid != null && grid.tryPay(cost);
    }

    /** 每次扣弹最多再受理一次。正时长阶段只能由 prepare 推进。 */
    void afterShot() {
        if (failed || job != null) return;
        accept();
        if (job != null && job.totalTicks() == 0) deliver();
    }

    private void accept() {
        if (target == null) return;
        var belt = tube.ammo.loadedBelt;
        boolean swapping = belt != null && !target.equals(belt.spec());
        if (tube.singleRoundLoading() ? tube.ammo.chamberedType != null
                : !swapping && belt != null && belt.remaining() > 0) return;
        int best = Integer.MAX_VALUE;
        AmmoPath chosen = null;
        for (var path : routes()) {
            if (!matches(path, target) || !path.provider().hasAmmo() || !path.provider().isSupplyOperational()
                    || !tube.canAcceptBelt(path.provider().getDeliverySpec())) continue;
            int cost = tube.ticksToNextRound(path);
            if (cost < best || cost == best && cost != Integer.MAX_VALUE && path.equals(route)) {
                best = cost;
                chosen = path;
            }
        }
        failed = true;
        route = chosen;
        if (chosen == null) return;
        var loader = chosen.transporter();
        int human = loader.getHumanReloadTimeTicks();
        int duration = human > 0 ? human : loader.getReloadTimeTicks();
        var candidate = new ReloadJob(chosen, target, round + 1,
                human > 0 ? ReloadJob.Stage.HUMAN : ReloadJob.Stage.MACHINE, duration);
        if (duration > 0 && !loader.claim(tube, candidate)) return;
        int count = chosen.provider().reserve(candidate);
        if (count <= 0) {
            loader.releaseClaim(tube, candidate);
            return;
        }
        candidate.reservedCount = count;
        job = candidate;
        round++;
        locked = swapping || belt != null && belt.hasRecharge() && belt.remaining() == 0;
        failed = false;
        if (human > 0) job.retimeHuman(loader.getOperatorTimeScale(tube));
        mark();
    }

    /** 承诺只按绑定实例核对。人工完成后释放人员，等待机械槽时不再认领。 */
    private void advance(boolean starting) {
        var loader = job.path.transporter();
        var provider = job.path.provider();
        if (!loader.isOperational() || !provider.isSupplyOperational()
                || !provider.holdsReservation(job, job.reservedCount)
                || job.totalTicks() > 0 && !loader.holdsCommitment(tube)) {
            failed = true;
            finish();
            return;
        }
        boolean human = job.stage() == ReloadJob.Stage.HUMAN;
        if (!job.isComplete()) {
            if (human && !starting) {
                if (!loader.claim(tube, job)) {
                    pause();
                    return;
                }
                job.retimeHuman(loader.getOperatorTimeScale(tube));
            }
            int ticks = loader.getAdvanceTicks(tube);
            if (ticks <= 0) {
                pause();
                return;
            }
            job.advance(ticks);
            mark();
            if (!job.isComplete()) return;
        }
        if (human && job.person != null) loader.releaseClaim(tube, job);
        if (human && loader.getReloadTimeTicks() > 0) {
            if (!loader.claimForMachineStage(tube, job)) {
                pause();
                return;
            }
            job.enterMachineStage(loader.getReloadTimeTicks());
            job.nextMarker = 0;
            mark();
            return;
        }
        deliver();
    }

    private void mark() {
        if (job.totalTicks() == 0) return;
        var loader = job.path.transporter() instanceof AmmoLoaderSubsystem machine ? machine : null;
        var markers = loader == null ? tube.humanMarkers : loader.markers(job.stage());
        AbstractSubsystem owner = loader == null ? tube : loader;
        boolean atTube = loader != null && job.stage() == ReloadJob.Stage.HUMAN;
        while (job.nextMarker < markers.size()) {
            float threshold = ReloadSoundMarkers.thresholdOf(markers.get(job.nextMarker).getKey());
            if (threshold > job.progress()) break;
            int index = job.nextMarker++;
            if (threshold < 0) continue;
            tube.getSubPart().part.assembly.getSubsystemController().recordEvent(new WeaponEvent.Mark(
                    owner.getSubPart().getId(), owner.getSubPart().subsystemIndex(owner), job.stage(), index,
                    atTube ? tube.getSubPart().getId() : -1, atTube ? tube.getSubPart().subsystemIndex(tube) : 0));
        }
    }

    private void pause() {
        job.advance(0);
        if (job.pausedTicks() >= 200) finish();
    }

    private void deliver() {
        var provider = job.path.provider();
        failed = true;
        if (matches(job.path, target) && provider.holdsReservation(job, job.reservedCount)
                && tube.canAcceptBelt(provider.getDeliverySpec())
                && (!tube.singleRoundLoading() || tube.ammo.chamberedType == null && job.reservedCount == 1)) {
            int count = provider.deliverReserved(job);
            if (count == job.reservedCount) {
                tube.ammo.deliver(provider, job.spec, count);
                failed = tube.ammo.peekRoundForShot() == null;
            } else if (count > 0 && !provider.returnBelt(new io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt(job.spec, count))) {
                MachineMax.LOGGER.warn("拒收后未能退回 {} 发弹药", count);
            }
        }
        finish();
    }

    void finish() {
        if (job == null) return;
        job.path.transporter().releaseClaim(tube, job);
        job.path.provider().releaseReservation(job);
        job = null;
        locked = false;
    }
}
