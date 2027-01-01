package com.simpleautofarm.block;

import com.simpleautofarm.SimpleAutoFarm;
import com.simpleautofarm.SimpleAutoFarmConfig;
import com.simpleautofarm.item.MaterialCardItem;
import com.simpleautofarm.util.MaterialPools;
import com.simpleautofarm.ae.Ae2Compat;
import com.simpleautofarm.ae.IAe2Node;
import com.simpleautofarm.item.UpgradeItem;
import com.simpleautofarm.item.UpgradeType;
import com.simpleautofarm.menu.FarmMenu;
import com.simpleautofarm.rs.IRsNetworkNode;
import com.simpleautofarm.rs.RsCompat;
import com.simpleautofarm.util.SeedHelper;
import com.simpleautofarm.util.StackCodecs;
import com.simpleautofarm.util.UpgradeEffects;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Containers;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BambooSaplingBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.PitcherCropBlock;
import net.minecraft.world.level.block.SaplingBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.EnergyStorage;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import net.neoforged.neoforge.items.ItemStackHandler;
import net.neoforged.neoforge.items.wrapper.CombinedInvWrapper;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;

public class FarmBlockEntity extends BlockEntity implements MenuProvider, ContainerData, IEnergyStorage {

    public static final int INPUT_SLOTS = 9;
    public static final int OUTPUT_SLOTS = 27;
    public static final int UPGRADE_SLOTS = 3;

    public static final int BASE_ENERGY_CAPACITY = 20_000;
    public static final int MAX_ENERGY_RECEIVE = 2_000;
    public static final int ENERGY_PER_TICK_PER_SLOT = 100;
    /** Baseline production time: 30 seconds (600 ticks), shortened by speed upgrades. */
    public static final int BASE_PRODUCTION_TICKS = 600;
    public static final int MAX_CHARGE_PER_CLICK = 5_000;
    public static final int DEFAULT_STACK_LIMIT = 64;

    private final ItemStackHandler inputHandler = new ItemStackHandler(INPUT_SLOTS) {
        @Override
        public boolean isItemValid(int slot, ItemStack stack) {
            return isValidSample(stack);
        }

        @Override
        public int getSlotLimit(int slot) {
            return 1;
        }

        @Override
        protected void onContentsChanged(int slot) {
            setChanged();
        }
    };

    private final DeepStackHandler outputHandler = new DeepStackHandler(OUTPUT_SLOTS, this);

    private final ItemStackHandler upgradeHandler = new ItemStackHandler(UPGRADE_SLOTS) {
        @Override
        public boolean isItemValid(int slot, ItemStack stack) {
            if (!(stack.getItem() instanceof UpgradeItem upgrade)) {
                return false;
            }
            if (!acceptsUpgrade(upgrade)) {
                return false;
            }
            // At most one upgrade of each type per machine, and the combined upgrade never shares a
            // machine with Speed/Efficiency (it replaces both).
            for (int i = 0; i < UPGRADE_SLOTS; i++) {
                if (i == slot) {
                    continue;
                }
                ItemStack other = getStackInSlot(i);
                if (!other.isEmpty() && other.getItem() instanceof UpgradeItem otherUpgrade
                        && (otherUpgrade.getType() == upgrade.getType()
                                || upgrade.getType().conflictsWith(otherUpgrade.getType()))) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public int getSlotLimit(int slot) {
            return 1;
        }

        @Override
        protected void onContentsChanged(int slot) {
            setChanged();
        }
    };

    private final IItemHandler automationHandler = new AutomationHandler();

    /**
     * Second product page of this machine; only farms with {@link #hasOverflowPage()} use it. It holds the
     * items that no longer fit in the main band, so a full machine keeps producing instead of stalling.
     */
    private final ItemStackHandler overflowHandler = createOutputHandler(OUTPUT_SLOTS);

    private final MachineEnergyStorage energyStorage = new MachineEnergyStorage(this);

    /** Global growth progress of the current batch (0..getProductionTicks()). */
    private int progress;
    /** Fractional energy accumulated toward the next progress step. */
    private int growthBuffer;

    private boolean autoEject;

    /** Optional AE2 grid node; null when AE2 is not installed. */
    private final IAe2Node ae2Node;

    /** Optional Refined Storage network node; null when Refined Storage is not installed. */
    private final IRsNetworkNode rsNode;

    /**
     * Cached "RS connected" flag for the GUI, refreshed every 5 ticks (the probe walks all six
     * neighbours, so it must not run from ContainerData#get, which is read every tick).
     */
    private boolean rsConnected;

    /** ContainerData slot 6 bit: the machine is on an active AE2 grid. */
    public static final int NETWORK_AE = 1;
    /** ContainerData slot 6 bit: the machine is attached to a Refined Storage network. */
    public static final int NETWORK_RS = 2;

    private static final Logger LOGGER = LogUtils.getLogger();

    public FarmBlockEntity(BlockPos pos, BlockState blockState) {
        this(SimpleAutoFarm.AUTO_FARM_BLOCK_ENTITY.get(), pos, blockState);
    }

    /** Machines that reuse the farm logic (e.g. the ore farm) pass their own block entity type. */
    protected FarmBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState blockState) {
        super(type, pos, blockState);
        this.ae2Node = Ae2Compat.create(this, blockState.getBlock());
        this.rsNode = RsCompat.create(this);
    }

    /**
     * Hook: which items may sit in the input (sample) slots. The crop farm accepts plants;
     * the ore farm overrides this with the {@code c:ores} / {@code c:raw_materials} tags.
     * Public so the menu routes shift-clicks with the very same rule the slots enforce.
     */
    public boolean isValidSample(ItemStack stack) {
        // A material card only fits the machine that owns its category; the crop farm draws crops, trees
        // and plants, the ore farm overrides this for the ore card.
        if (MaterialCardItem.kindOf(stack) != null) {
            return acceptsMaterialCard(MaterialCardItem.kindOf(stack));
        }
        return SeedHelper.isPlant(stack);
    }

    /** Which material cards this machine accepts; the crop farm takes everything but ore. */
    protected boolean acceptsMaterialCard(MaterialCardItem.Kind kind) {
        return kind != MaterialCardItem.Kind.ORE;
    }

    /**
     * Which upgrade types this machine accepts. The automatic smelting upgrade is ore-farm only;
     * the crop farm and the other farm-style machines (beehive, mob farm, fluid farm) refuse it.
     */
    protected boolean acceptsUpgrade(UpgradeItem upgrade) {
        return upgrade.getType() != UpgradeType.SMELT;
    }

    /**
     * The sample a material card stands for this batch, or {@code null} when this machine has no card of
     * that kind (or its pool is empty). Drawn fresh every batch, so the card itself is never consumed.
     */
    @Nullable
    protected ItemStack resolveRandomSample(ItemStack card, @Nullable ServerLevel level) {
        MaterialCardItem.Kind kind = MaterialCardItem.kindOf(card);
        if (kind == null || !acceptsMaterialCard(kind) || level == null) {
            return null;
        }
        return MaterialPools.pick(kind, level.getRandom().nextLong());
    }

    // ---------- AE2 grid-node / Refined Storage network-node lifecycle ----------

    @Override
    public void clearRemoved() {
        super.clearRemoved();
        if (ae2Node != null) {
            ae2Node.onLoad();
        }
        if (rsNode != null) {
            rsNode.onLoad();
        }
    }

    @Override
    public void setRemoved() {
        if (ae2Node != null) {
            ae2Node.onRemoved();
        }
        if (rsNode != null) {
            rsNode.onRemoved();
        }
        super.setRemoved();
    }

    @Override
    public void onChunkUnloaded() {
        if (ae2Node != null) {
            ae2Node.onRemoved();
        }
        if (rsNode != null) {
            rsNode.onRemoved();
        }
        super.onChunkUnloaded();
    }

    // ---------- upgrade lookups ----------

    /** True when a creative upgrade is installed (it overrides every other upgrade). */
    protected boolean hasCreativeUpgrade() {
        for (int i = 0; i < UPGRADE_SLOTS; i++) {
            ItemStack stack = upgradeHandler.getStackInSlot(i);
            if (!stack.isEmpty() && stack.getItem() instanceof UpgradeItem upgrade && upgrade.getType() == UpgradeType.CREATIVE) {
                return true;
            }
        }
        return false;
    }

    /** Highest tier (0 = none) of the given upgrade type currently installed. */
    private int getUpgradeTier(UpgradeType type) {
        if (hasCreativeUpgrade()) {
            return 0; // the creative upgrade ignores every other upgrade
        }
        int tier = 0;
        for (int i = 0; i < UPGRADE_SLOTS; i++) {
            ItemStack stack = upgradeHandler.getStackInSlot(i);
            if (!stack.isEmpty() && stack.getItem() instanceof UpgradeItem upgrade && upgrade.getType() == type) {
                tier = Math.max(tier, upgrade.getTier());
            }
        }
        return tier;
    }

    /** Ticks required to finish one batch of growth. */
    public int getProductionTicks() {
        if (hasCreativeUpgrade()) {
            return 20; // one batch per second
        }
        int tier = Math.max(getUpgradeTier(UpgradeType.SPEED), getUpgradeTier(UpgradeType.MOTION));
        return tier > 0 ? UpgradeEffects.speedFarmSeconds(tier) * 20 : BASE_PRODUCTION_TICKS;
    }

    /** Energy-consumption multiplier: 1 + speed% + motion(speed-efficiency)% + yield% + fortune% - efficiency% (floored). */
    private double getEnergyMultiplier() {
        double multiplier = 1.0;
        int speedTier = getUpgradeTier(UpgradeType.SPEED);
        int motionTier = getUpgradeTier(UpgradeType.MOTION);
        int yieldTier = getUpgradeTier(UpgradeType.YIELD);
        int fortuneTier = getUpgradeTier(UpgradeType.FORTUNE);
        int efficiencyTier = getUpgradeTier(UpgradeType.EFFICIENCY);
        if (speedTier > 0) {
            multiplier += UpgradeEffects.speedFarmEnergyPercent(speedTier) / 100.0;
        }
        if (motionTier > 0) {
            // The combined upgrade carries both lines, so its +speed% and -efficiency% cancel out.
            multiplier += UpgradeEffects.speedFarmEnergyPercent(motionTier) / 100.0;
            multiplier -= UpgradeEffects.efficiencyFarmEnergyPercent(motionTier) / 100.0;
        }
        if (yieldTier > 0) {
            multiplier += UpgradeEffects.yieldEnergyPercent(yieldTier) / 100.0;
        }
        if (fortuneTier > 0) {
            multiplier += UpgradeEffects.fortuneEnergyPercent(fortuneTier) / 100.0;
        }
        if (efficiencyTier > 0) {
            multiplier -= UpgradeEffects.efficiencyFarmEnergyPercent(efficiencyTier) / 100.0;
        }
        return Math.max(0.05, multiplier);
    }

    /** Multiplier applied to each harvested product's count (1 = no yield upgrade). */
    public int getProductionMultiplier() {
        if (hasCreativeUpgrade()) {
            return Integer.MAX_VALUE;
        }
        int tier = getUpgradeTier(UpgradeType.YIELD);
        return tier > 0 ? UpgradeEffects.yieldMultiplier(tier) : 1;
    }

    /**
     * Random extra output of the fortune upgrade: every multiplier from 1x to (tier + 1)x has the
     * same chance (T1 = 1x/2x at 50% each, T2 = 1x/2x/3x at 33% each, ...).
     * Returns 1 when no fortune upgrade is installed.
     */
    protected int rollFortune(Level level) {
        int tier = getUpgradeTier(UpgradeType.FORTUNE);
        return tier > 0 ? 1 + level.random.nextInt(tier + 1) : 1;
    }

    /** Per-slot stack limit for output items: the yield upgrade sets the base, the fortune upgrade multiplies it. */
    public int getStackLimit() {
        if (hasCreativeUpgrade()) {
            return Integer.MAX_VALUE;
        }
        int yieldTier = getUpgradeTier(UpgradeType.YIELD);
        int limit = yieldTier > 0 ? UpgradeEffects.yieldStackLimit(yieldTier) : DEFAULT_STACK_LIMIT;
        int fortuneTier = getUpgradeTier(UpgradeType.FORTUNE);
        if (fortuneTier > 0) {
            limit = (int) Math.min(Integer.MAX_VALUE, (long) limit * UpgradeEffects.fortuneStackFactor(fortuneTier));
        }
        return limit;
    }

    /** Total internal energy capacity (grows with the efficiency / combined upgrade). */
    public int getEnergyCapacity() {
        if (hasCreativeUpgrade()) {
            return Integer.MAX_VALUE;
        }
        int tier = Math.max(getUpgradeTier(UpgradeType.EFFICIENCY), getUpgradeTier(UpgradeType.MOTION));
        double multiplier = tier > 0 ? 1.0 + UpgradeEffects.efficiencyCachePercent(tier) / 100.0 : 1.0;
        return (int) (BASE_ENERGY_CAPACITY * multiplier);
    }

    /** Maximum FE received per tick from outside (grows with the efficiency / combined upgrade). */
    public int getMaxEnergyReceive() {
        int tier = Math.max(getUpgradeTier(UpgradeType.EFFICIENCY), getUpgradeTier(UpgradeType.MOTION));
        double multiplier = tier > 0 ? 1.0 + UpgradeEffects.efficiencyInputPercent(tier) / 100.0 : 1.0;
        return (int) (MAX_ENERGY_RECEIVE * multiplier);
    }

    /** FE consumed per tick for the currently planted crops, after all upgrades. */
    public int getEnergyConsumptionPerTick() {
        if (hasCreativeUpgrade()) {
            return 0; // creative: no energy required
        }
        int planted = countPlanted();
        if (planted == 0) {
            return 0;
        }
        return Math.max(1, (int) (ENERGY_PER_TICK_PER_SLOT * (double) planted * getEnergyMultiplier()));
    }

    // ---------- ticking ----------

    public static void serverTick(Level level, BlockPos pos, BlockState state, FarmBlockEntity farm) {
        farm.tickServer(level);
    }

    private void tickServer(Level level) {
        // Safety net for placement paths where clearRemoved() ran before the level was assigned:
        // joining the RS network is idempotent, so this is a no-op once connected.
        if (rsNode != null) {
            rsNode.onLoad();
            // The probe looks at the six neighbours, so it runs on the same 5-tick stagger as the
            // auto-eject (never per ContainerData read) and also when auto-eject is off: the GUI
            // shows the connection state independently of the toggle.
            if (Math.floorMod(level.getGameTime() + worldPosition.asLong(), 5) == 0) {
                this.rsConnected = rsNode.isConnected();
            }
        }
        if (hasCreativeUpgrade()) {
            // Creative: no energy is needed, so keep the internal cache full.
            energyStorage.setEnergy(getEnergyCapacity());
        } else {
            // Capacity may have shrunk after an efficiency upgrade was removed.
            energyStorage.clampEnergy();
        }

        int planted = countPlanted();
        boolean changed = false;

        if (planted == 0) {
            if (progress != 0 || growthBuffer != 0) {
                progress = 0;
                growthBuffer = 0;
                changed = true;
            }
        } else if (progress >= getProductionTicks()) {
            // batch ready -> harvest every planted seed at once (seed markers stay in place);
            // item-less machines (the fluid farm and the mob farm) finish through produceWithoutItems()
            List<ItemStack> products = computeProductsForAll(level);
            boolean ready = products.isEmpty() ? produceWithoutItems() : canFitProducts(products);
            if (ready) {
                for (ItemStack product : products) {
                    insertProduct(product);
                }
                onBatchProduced(level, planted);
                progress = 0;
                growthBuffer = 0;
                changed = true;
            }
        } else {
            int costPerTick = getEnergyConsumptionPerTick();
            if (costPerTick <= 0) {
                // creative (or otherwise free): progress every tick without consuming energy
                progress++;
                changed = true;
            } else {
                int available = energyStorage.getEnergyStored();
                if (available > 0) {
                    int consume = Math.min(available, costPerTick);
                    energyStorage.consumeEnergy(consume, false);
                    growthBuffer += consume;
                    if (growthBuffer >= costPerTick) {
                        growthBuffer -= costPerTick;
                        progress++;
                    }
                    changed = true;
                }
            }
        }

        // Eject only every 5 ticks (staggered by position): many farms inserting into AE
        // on every tick is far too expensive.
        if (autoEject && Math.floorMod(level.getGameTime() + worldPosition.asLong(), 5) == 0) {
            // Digital networks first (order from the config: AE2 by default, RS optional), then
            // plain IItemHandler neighbours, and if nothing accepts the products stay in the machine.
            if (ejectToDigitalNetworks()) {
                changed = true;
            }
            if (ejectToAdjacent(level)) {
                changed = true;
            }
            if (ejectByproducts(level)) {
                changed = true;
            }
        }

        if (changed) {
            setChanged();
        }
        syncContent(level);
    }

    /** True when the farm holds any crop seed or produce (input or output slot, excluding upgrades). */
    private boolean hasContent() {
        for (int i = 0; i < INPUT_SLOTS; i++) {
            if (!inputHandler.getStackInSlot(i).isEmpty()) {
                return true;
            }
        }
        for (int i = 0; i < OUTPUT_SLOTS; i++) {
            if (!outputHandler.getStackInSlot(i).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** Toggles the block's {@link FarmBlock#CONTENT} blockstate so the model shows/hides the wheat. */
    private void syncContent(Level level) {
        if (level.isClientSide()) {
            return;
        }
        BlockState st = level.getBlockState(worldPosition);
        boolean content = hasContent();
        if (st.getValue(FarmBlock.CONTENT) != content) {
            level.setBlock(worldPosition, st.setValue(FarmBlock.CONTENT, content), 3);
        }
    }

    private int countPlanted() {
        int count = 0;
        for (int i = 0; i < INPUT_SLOTS; i++) {
            if (!inputHandler.getStackInSlot(i).isEmpty()) {
                count++;
            }
        }
        return count;
    }

    private List<ItemStack> computeProductsForAll(Level level) {
        List<ItemStack> products = new ArrayList<>();
        int multiplier = getProductionMultiplier();
        for (int i = 0; i < INPUT_SLOTS; i++) {
            ItemStack seed = inputHandler.getStackInSlot(i);
            if (seed.isEmpty()) {
                continue;
            }
            List<ItemStack> made = productsOf(level, seed);
            for (ItemStack product : made) {
                long count = (long) product.getCount() * multiplier * rollFortune(level);
                int clamped = count > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) count;
                products.add(product.copyWithCount(clamped));
            }
        }
        return products;
    }

    /**
     * What one input slot produces this batch. A material card draws a fresh sample and, when that sample
     * yields nothing at all (a removed or unsupported crop), draws again a couple of times before giving up
     * on this batch with a debug line.
     */
    private List<ItemStack> productsOf(Level level, ItemStack seed) {
        MaterialCardItem.Kind kind = MaterialCardItem.kindOf(seed);
        if (kind == null) {
            return computeProducts(level, seed);
        }
        if (!(level instanceof ServerLevel serverLevel)) {
            return List.of();
        }
        for (int attempt = 0; attempt < MaterialPools.PICK_ATTEMPTS; attempt++) {
            ItemStack drawn = resolveRandomSample(seed, serverLevel);
            if (drawn == null) {
                break;
            }
            List<ItemStack> products = computeProducts(level, drawn);
            if (!products.isEmpty()) {
                return products;
            }
            LOGGER.debug("Material card {} drew {} which yields nothing (attempt {}/{})",
                    kind, drawn.getItem(), attempt + 1, MaterialPools.PICK_ATTEMPTS);
        }
        return List.of();
    }

    /**
     * Called right after a finished batch was inserted into the output slots, so derived machines can
     * add by-products (the beehive's honey). {@code planted} is the number of occupied input slots.
     */
    protected void onBatchProduced(Level level, int planted) {
    }

    /**
     * Hook: true for machines whose batch produces no items at all. An empty product list would
     * otherwise look like "output is full" and stall the machine, so those machines finish the
     * batch and do all of their work in {@link #onBatchProduced(Level, int)} instead.
     */
    protected boolean produceWithoutItems() {
        return false;
    }

    protected List<ItemStack> computeProducts(Level level, ItemStack seed) {
        Item item = seed.getItem();
        if (item instanceof BlockItem blockItem) {
            Block block = blockItem.getBlock();
            if (block instanceof CropBlock cropBlock) {
                if (level instanceof ServerLevel serverLevel) {
                    BlockState grown = cropBlock.getStateForAge(cropBlock.getMaxAge());
                    return Block.getDrops(grown, serverLevel, this.worldPosition, this);
                }
                return List.of();
            }
            if (block instanceof CocoaBlock) {
                // Cocoa is not a CropBlock (it grows on jungle logs) and only drops 3 beans at age 2;
                // its default state would give a single bean, i.e. no net gain.
                if (level instanceof ServerLevel serverLevel) {
                    BlockState grown = block.defaultBlockState().setValue(CocoaBlock.AGE, CocoaBlock.MAX_AGE);
                    List<ItemStack> drops = Block.getDrops(grown, serverLevel, this.worldPosition, this);
                    if (!drops.isEmpty()) {
                        return drops;
                    }
                }
                return List.of(new ItemStack(Items.COCOA_BEANS, 3));
            }
            if (block instanceof PitcherCropBlock) {
                // Pitcher crop is a growable crop but extends DoublePlantBlock (not CropBlock); the lower
                // half of a fully grown plant drops the pitcher plant item, younger ages drop a pod.
                if (level instanceof ServerLevel serverLevel) {
                    BlockState grown = block.defaultBlockState().setValue(PitcherCropBlock.AGE, PitcherCropBlock.MAX_AGE);
                    List<ItemStack> drops = Block.getDrops(grown, serverLevel, this.worldPosition, this);
                    if (!drops.isEmpty()) {
                        return drops;
                    }
                }
                return List.of(new ItemStack(Items.PITCHER_PLANT));
            }
            if (block instanceof StemBlock) {
                return stemFruit(block);
            }
            if (block instanceof SaplingBlock || block instanceof BambooSaplingBlock) {
                return saplingProducts(level, block);
            }
            // generic plants: sugarcane, cactus, flowers, mushrooms, saplings, bushes, ...
            if (level instanceof ServerLevel serverLevel) {
                List<ItemStack> drops = Block.getDrops(block.defaultBlockState(), serverLevel, this.worldPosition, this);
                return drops.isEmpty() ? List.of(new ItemStack(block.asItem())) : drops;
            }
            return List.of();
        }
        if (seed.is(Items.NETHER_WART)) {
            return List.of(new ItemStack(Items.NETHER_WART, 2 + level.random.nextInt(3)));
        }
        return List.of();
    }

    /** Pumpkin/melon stems produce their attached fruit (pumpkin_stem -> pumpkin). */
    private List<ItemStack> stemFruit(Block stemBlock) {
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(stemBlock);
        if (key == null) {
            return List.of();
        }
        String path = key.getPath();
        if (!path.endsWith("_stem")) {
            return List.of();
        }
        String fruitPath = path.substring(0, path.length() - "_stem".length());
        Block fruit = findBlock(key.getNamespace(), fruitPath);
        return fruit != null ? List.of(new ItemStack(fruit.asItem())) : List.of();
    }

    /**
     * Tree saplings produce their log (oak_sapling -> oak_log) plus one sapling back, because a real
     * tree loses saplings from its leaves and without that drop the farm would eat its own seed and
     * never be self-sustaining. Bamboo works the same way (bamboo_sapling -> bamboo + one sapling).
     */
    private List<ItemStack> saplingProducts(Level level, Block saplingBlock) {
        ItemStack seed = new ItemStack(saplingBlock.asItem());
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(saplingBlock);
        if (key == null) {
            return List.of(seed);
        }
        String path = key.getPath();
        String material;
        if (path.equals("mangrove_propagule")) {
            material = "mangrove";
        } else if (path.endsWith("_sapling")) {
            material = path.substring(0, path.length() - "_sapling".length());
        } else {
            return List.of(seed);
        }
        Block log = findBlock(key.getNamespace(), material + "_log");
        if (log == null) {
            log = findBlock(key.getNamespace(), material);
        }
        if (log != null && log != saplingBlock) {
            // 3..5 logs plus the sapling the tree gives back; both scale with the yield/fortune upgrades.
            return List.of(new ItemStack(log.asItem(), 3 + level.random.nextInt(3)), seed);
        }
        return List.of(seed);
    }

    @Nullable
    private static Block findBlock(String namespace, String path) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(namespace, path);
        return BuiltInRegistries.BLOCK.containsKey(id) ? BuiltInRegistries.BLOCK.get(id) : null;
    }

    /**
     * Hook: an extra output handler that takes whatever the main 27-slot output cannot (the mob farm's
     * overflow page). Machines without an overflow page keep the {@code null} default, which leaves
     * every insert, capacity check, auto-eject and AE push below exactly as it was.
     */
    @Nullable
    /** Whether this machine has the second product page; the crop and ore farms do, the beehive does not. */
    protected boolean hasOverflowPage() {
        return true;
    }

    /** The overflow page as menus see it, or {@code null} when this machine has a single page. */
    @Nullable
    public IItemHandler getOverflowPageHandler() {
        return getOverflowOutput();
    }

    protected IItemHandler getOverflowOutput() {
        return hasOverflowPage() ? overflowHandler : null;
    }

    /** Creates a handler with the same deep-stacking rules as the main output (used by overflow pages). */
    protected ItemStackHandler createOutputHandler(int size) {
        return new DeepStackHandler(size, this);
    }

    private boolean canFitProducts(List<ItemStack> products) {
        IItemHandler overflow = getOverflowOutput();
        for (ItemStack product : products) {
            ItemStack remainder = ItemHandlerHelper.insertItemStacked(outputHandler, product.copy(), true);
            if (remainder.isEmpty()) {
                continue;
            }
            // The main band is full: this batch only fits when the overflow page takes the rest.
            if (overflow == null
                    || !ItemHandlerHelper.insertItemStacked(overflow, remainder, true).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private void insertProduct(ItemStack product) {
        ItemStack remainder = ItemHandlerHelper.insertItemStacked(outputHandler, product, false);
        IItemHandler overflow = getOverflowOutput();
        if (!remainder.isEmpty() && overflow != null) {
            ItemHandlerHelper.insertItemStacked(overflow, remainder, false);
        }
    }

    /**
     * Offers fluid to the AE2 network when the node is connected and takes it. By-products (the
     * beehive's honey) push through here from {@link #ejectByproducts(Level)} so the grid node stays
     * encapsulated in this class.
     *
     * @return the amount of fluid the network accepted, in mB.
     */
    protected long insertFluidIntoAe(FluidStack stack) {
        if (ae2Node == null || !ae2Node.isActive() || stack.isEmpty()) {
            return 0L;
        }
        return ae2Node.insertFluid(stack);
    }

    /**
     * Called from the auto-eject block so subclasses can push by-products (the beehive's honey) to
     * the neighbours together with the items. The base machine has none, so nothing moves here.
     */
    protected boolean ejectByproducts(Level level) {
        return false;
    }

    /**
     * The machine's product pages: the main band always, the overflow page only when the machine has
     * one (the mob farm). A machine without an overflow page therefore behaves exactly as before.
     */
    private List<IItemHandlerModifiable> outputPages() {
        List<IItemHandlerModifiable> pages = new ArrayList<>(2);
        pages.add(outputHandler);
        IItemHandler overflow = getOverflowOutput();
        if (overflow instanceof IItemHandlerModifiable modifiable) {
            pages.add(modifiable);
        }
        return pages;
    }

    /** Pushes output items into adjacent containers when auto-eject is enabled. */
    private boolean ejectToAdjacent(Level level) {
        boolean moved = false;
        List<IItemHandlerModifiable> pages = outputPages();
        for (Direction dir : Direction.values()) {
            BlockPos neighbor = worldPosition.relative(dir);
            // Farms are isolated from each other: never feed a neighbouring farm's input buffer.
            if (level.getBlockEntity(neighbor) instanceof FarmBlockEntity) {
                continue;
            }
            IItemHandler target = level.getCapability(Capabilities.ItemHandler.BLOCK, neighbor, dir.getOpposite());
            if (target == null) {
                continue;
            }
            for (IItemHandlerModifiable page : pages) {
                if (pushNeighbour(target, page)) {
                    moved = true;
                }
            }
        }
        return moved;
    }

    /** Offers every non-empty slot of {@code source} to one neighbouring handler. */
    private static boolean pushNeighbour(IItemHandler target, IItemHandlerModifiable source) {
        boolean moved = false;
        for (int i = 0; i < source.getSlots(); i++) {
            ItemStack stack = source.getStackInSlot(i);
            if (stack.isEmpty()) {
                continue;
            }
            ItemStack remainder = ItemHandlerHelper.insertItemStacked(target, stack, false);
            if (remainder.getCount() != stack.getCount()) {
                source.setStackInSlot(i, remainder);
                moved = true;
            }
        }
        return moved;
    }

    /**
     * Runs the two digital-network passes in the configured order: AE2 first by default, Refined
     * Storage first when the config says so. The second network still gets whatever the first one
     * refused, so a full AE2 grid falls through to RS (and vice versa) in the same tick.
     */
    private boolean ejectToDigitalNetworks() {
        boolean moved = false;
        boolean rsFirst = SimpleAutoFarmConfig.AUTO_EJECT_PRIORITY.get()
                == SimpleAutoFarmConfig.EjectPriority.RS;
        // The ModList check keeps RsCompat (and every RS class it references) out of the
        // class-loading path when Refined Storage is not installed.
        if (rsFirst && ModList.get().isLoaded("refinedstorage") && ejectToRs()) {
            moved = true;
        }
        if (ae2Node != null && ae2Node.isActive() && ejectToAe()) {
            moved = true;
        }
        if (!rsFirst && ModList.get().isLoaded("refinedstorage") && ejectToRs()) {
            moved = true;
        }
        return moved;
    }

    /** Pushes output items directly into the connected AE2 network. */
    private boolean ejectToAe() {
        boolean moved = false;
        for (IItemHandlerModifiable page : outputPages()) {
            if (pushToAe(page)) {
                moved = true;
            }
        }
        return moved;
    }

    /** Offers every non-empty slot of {@code source} to the AE2 network. */
    private boolean pushToAe(IItemHandlerModifiable source) {
        boolean moved = false;
        for (int i = 0; i < source.getSlots(); i++) {
            ItemStack stack = source.getStackInSlot(i);
            if (stack.isEmpty()) {
                continue;
            }
            long inserted = ae2Node.insert(stack);
            if (inserted <= 0) {
                continue;
            }
            int remaining = stack.getCount() - (int) Math.min(inserted, stack.getCount());
            source.setStackInSlot(i, remaining > 0 ? stack.copyWithCount(remaining) : ItemStack.EMPTY);
            moved = true;
        }
        return moved;
    }

    /** Pushes output items directly into the machine's Refined Storage network. */
    private boolean ejectToRs() {
        if (rsNode == null) {
            return false;
        }
        boolean moved = false;
        for (IItemHandlerModifiable page : outputPages()) {
            if (pushToRs(page)) {
                moved = true;
            }
        }
        return moved;
    }

    /**
     * Offers every non-empty slot of {@code source} to the Refined Storage network. The network
     * accepts what fits and the slot only shrinks by that amount, so a full (or missing) RS storage
     * never eats the products.
     */
    private boolean pushToRs(IItemHandlerModifiable source) {
        boolean moved = false;
        for (int i = 0; i < source.getSlots(); i++) {
            ItemStack stack = source.getStackInSlot(i);
            if (stack.isEmpty()) {
                continue;
            }
            long inserted = rsNode.insert(stack);
            if (inserted <= 0) {
                continue;
            }
            int remaining = stack.getCount() - (int) Math.min(inserted, stack.getCount());
            source.setStackInSlot(i, remaining > 0 ? stack.copyWithCount(remaining) : ItemStack.EMPTY);
            moved = true;
        }
        return moved;
    }

    // ---------- energy ----------

    public void chargeFromItem(IEnergyStorage source) {
        int toExtract = Math.min(source.getEnergyStored(), MAX_CHARGE_PER_CLICK);
        int extracted = source.extractEnergy(toExtract, false);
        int accepted = energyStorage.receiveEnergy(extracted, false);
        if (accepted < extracted) {
            source.receiveEnergy(extracted - accepted, false);
        }
        setChanged();
    }

    @Override
    public int receiveEnergy(int toReceive, boolean simulate) {
        return energyStorage.receiveEnergy(toReceive, simulate);
    }

    @Override
    public int extractEnergy(int toExtract, boolean simulate) {
        return energyStorage.extractEnergy(toExtract, simulate);
    }

    @Override
    public int getEnergyStored() {
        return energyStorage.getEnergyStored();
    }

    @Override
    public int getMaxEnergyStored() {
        return energyStorage.getMaxEnergyStored();
    }

    @Override
    public boolean canExtract() {
        return energyStorage.canExtract();
    }

    @Override
    public boolean canReceive() {
        return energyStorage.canReceive();
    }

    public IEnergyStorage getEnergyStorage() {
        return this;
    }

    public IItemHandler getItemHandler() {
        return automationHandler;
    }

    /**
     * The machine as pipes and hoppers see it: <b>output only</b>. The product bands (including the
     * overflow page) can be read and extracted from, but nothing is ever accepted — the samples and the
     * upgrade cards are deliberately invisible here, so automation cannot steal a marker or a card.
     * The menu keeps using the internal handlers and is not affected.
     */
    private final class AutomationHandler implements IItemHandler {

        @Override
        public int getSlots() {
            int slots = 0;
            for (IItemHandlerModifiable page : outputPages()) {
                slots += page.getSlots();
            }
            return slots;
        }

        /** Maps a flat automation slot onto its page and slot inside that page. */
        private IItemHandlerModifiable pageOf(int slot) {
            int offset = slot;
            for (IItemHandlerModifiable page : outputPages()) {
                if (offset < page.getSlots()) {
                    return page;
                }
                offset -= page.getSlots();
            }
            return null;
        }

        private int localSlot(int slot) {
            int offset = slot;
            for (IItemHandlerModifiable page : outputPages()) {
                if (offset < page.getSlots()) {
                    return offset;
                }
                offset -= page.getSlots();
            }
            return -1;
        }

        @Override
        public ItemStack getStackInSlot(int slot) {
            IItemHandlerModifiable page = pageOf(slot);
            return page == null ? ItemStack.EMPTY : page.getStackInSlot(localSlot(slot));
        }

        @Override
        public int getSlotLimit(int slot) {
            IItemHandlerModifiable page = pageOf(slot);
            return page == null ? 0 : page.getSlotLimit(localSlot(slot));
        }

        @Override
        public boolean isItemValid(int slot, ItemStack stack) {
            // Output only: a hopper must never push anything into the machine.
            return false;
        }

        @Override
        public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            return stack;
        }

        @Override
        public ItemStack extractItem(int slot, int amount, boolean simulate) {
            IItemHandlerModifiable page = pageOf(slot);
            return page == null ? ItemStack.EMPTY : page.extractItem(localSlot(slot), amount, simulate);
        }
    }

    /** The AE2 grid node (or null when AE2 is not installed). Exposed to AE2 via capability. */
    public IAe2Node getAe2Node() {
        return ae2Node;
    }

    /**
     * The Refined Storage network node (or null when RS is not installed). Exposed to RS through
     * the {@code NetworkNodeContainerProvider} capability so cables connect to the machine.
     */
    public IRsNetworkNode getRsNode() {
        return rsNode;
    }

    // ---------- inventory access (used by the menu) ----------

    public IItemHandler getInputHandler() {
        return inputHandler;
    }

    public IItemHandler getOutputHandler() {
        return outputHandler;
    }

    public IItemHandler getUpgradeHandler() {
        return upgradeHandler;
    }

    /**
     * Shift-right-click insertion: adds the held upgrade if no upgrade of that type is present,
     * or replaces an existing lower-tier upgrade of the same type (returning the old one).
     */
    public boolean tryInsertUpgrade(Player player, ItemStack held, UpgradeItem upgrade) {
        if (!acceptsUpgrade(upgrade)) {
            return false;
        }
        // The combined upgrade replaces Speed and Efficiency, so it can never join a machine that
        // already holds either of them (and vice versa).
        for (int i = 0; i < UPGRADE_SLOTS; i++) {
            ItemStack slotStack = upgradeHandler.getStackInSlot(i);
            if (!slotStack.isEmpty() && slotStack.getItem() instanceof UpgradeItem other
                    && upgrade.getType().conflictsWith(other.getType())) {
                return false;
            }
        }
        int typeSlot = -1;
        for (int i = 0; i < UPGRADE_SLOTS; i++) {
            ItemStack slotStack = upgradeHandler.getStackInSlot(i);
            if (!slotStack.isEmpty() && slotStack.getItem() instanceof UpgradeItem existing
                    && existing.getType() == upgrade.getType()) {
                typeSlot = i;
                break;
            }
        }
        if (typeSlot >= 0) {
            UpgradeItem existing = (UpgradeItem) upgradeHandler.getStackInSlot(typeSlot).getItem();
            if (upgrade.getTier() <= existing.getTier()) {
                return false;
            }
            ItemStack old = upgradeHandler.getStackInSlot(typeSlot).copy();
            upgradeHandler.setStackInSlot(typeSlot, held.copyWithCount(1));
            held.shrink(1);
            if (!player.getInventory().add(old)) {
                player.drop(old, false);
            }
            return true;
        }
        for (int i = 0; i < UPGRADE_SLOTS; i++) {
            if (upgradeHandler.getStackInSlot(i).isEmpty()) {
                upgradeHandler.setStackInSlot(i, held.copyWithCount(1));
                held.shrink(1);
                return true;
            }
        }
        return false;
    }

    public void toggleAutoEject() {
        this.autoEject = !this.autoEject;
        setChanged();
    }

    public boolean isAutoEject() {
        return this.autoEject;
    }

    /** True when the farm is connected to an active AE2 network (ready to receive products). */
    public boolean isAeConnected() {
        return ae2Node != null && ae2Node.isActive();
    }

    /**
     * True when the farm is attached to a live Refined Storage network. The value is refreshed
     * every 5 ticks from the six-direction probe (see {@link IRsNetworkNode#isConnected()}), so
     * unplugging or re-attaching a cable shows up within 5 ticks, without re-placing the machine.
     */
    public boolean isRsConnected() {
        return this.rsConnected;
    }

    public void dropContents(Level level) {
        for (int i = 0; i < INPUT_SLOTS; i++) {
            ItemStack stack = inputHandler.getStackInSlot(i);
            if (!stack.isEmpty()) {
                Containers.dropItemStack(level, worldPosition.getX(), worldPosition.getY(), worldPosition.getZ(), stack);
            }
        }
        if (hasOverflowPage()) {
            for (int i = 0; i < OUTPUT_SLOTS; i++) {
                ItemStack stack = overflowHandler.getStackInSlot(i);
                if (!stack.isEmpty()) {
                    Containers.dropItemStack(level, worldPosition.getX(), worldPosition.getY(),
                            worldPosition.getZ(), stack);
                }
            }
        }
        for (int i = 0; i < OUTPUT_SLOTS; i++) {
            ItemStack stack = outputHandler.getStackInSlot(i);
            if (!stack.isEmpty()) {
                Containers.dropItemStack(level, worldPosition.getX(), worldPosition.getY(), worldPosition.getZ(), stack);
            }
        }
        for (int i = 0; i < UPGRADE_SLOTS; i++) {
            ItemStack stack = upgradeHandler.getStackInSlot(i);
            if (!stack.isEmpty()) {
                Containers.dropItemStack(level, worldPosition.getX(), worldPosition.getY(), worldPosition.getZ(), stack);
            }
        }
    }

    // ---------- MenuProvider ----------

    @Override
    public Component getDisplayName() {
        return Component.translatable("block.simpleautofarm.auto_farm");
    }

    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int containerId, Inventory playerInventory, Player player) {
        return new FarmMenu(containerId, playerInventory, this.worldPosition);
    }

    // ---------- ContainerData (energy/progress/auto-eject/capacity/ticks/network sync) ----------

    @Override
    public int getCount() {
        return 7;
    }

    @Override
    public int get(int index) {
        return switch (index) {
            case 0 -> energyStorage.getEnergyStored();
            case 1 -> progress;
            case 2 -> autoEject ? 1 : 0;
            case 3 -> getEnergyCapacity();
            case 4 -> getProductionTicks();
            case 5 -> getEnergyConsumptionPerTick();
            // One slot, two flags: bit 0 = AE2, bit 1 = Refined Storage. A dedicated extra slot
            // would clash with the beehive (7-9) and fluid farm (7..DATA_SIZE) layouts.
            case 6 -> (isAeConnected() ? NETWORK_AE : 0) | (isRsConnected() ? NETWORK_RS : 0);
            default -> 0;
        };
    }

    @Override
    public void set(int index, int value) {
    }

    // ---------- persistence ----------

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        if (hasOverflowPage() && tag.contains("Overflow")) {
            overflowHandler.deserializeNBT(registries, tag.getCompound("Overflow"));
        }
        super.loadAdditional(tag, registries);
        if (tag.contains("Input")) {
            inputHandler.deserializeNBT(registries, tag.getCompound("Input"));
        }
        if (tag.contains("Output")) {
            outputHandler.deserializeNBT(registries, tag.getCompound("Output"));
        }
        if (tag.contains("Upgrades")) {
            upgradeHandler.deserializeNBT(registries, tag.getCompound("Upgrades"));
        }
        progress = tag.getInt("Progress");
        growthBuffer = tag.getInt("GrowthBuffer");
        autoEject = tag.getBoolean("AutoEject");
        if (tag.contains("Energy")) {
            energyStorage.setEnergy(tag.getInt("Energy"));
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        if (hasOverflowPage()) {
            // Old saves have no Overflow key, which simply loads as an empty page.
            tag.put("Overflow", overflowHandler.serializeNBT(registries));
        }
        super.saveAdditional(tag, registries);
        tag.put("Input", inputHandler.serializeNBT(registries));
        tag.put("Output", outputHandler.serializeNBT(registries));
        tag.put("Upgrades", upgradeHandler.serializeNBT(registries));
        tag.putInt("Progress", progress);
        tag.putInt("GrowthBuffer", growthBuffer);
        tag.putBoolean("AutoEject", autoEject);
        tag.putInt("Energy", energyStorage.getEnergyStored());
    }

    /**
     * Output handler that supports stacking beyond the item's own max stack size
     * (yield upgrade). Extraction stays capped at one vanilla stack (64) so the
     * player never pulls out more than a single group at a time.
     */
    private static final class DeepStackHandler extends ItemStackHandler {
        private final FarmBlockEntity be;

        DeepStackHandler(int size, FarmBlockEntity be) {
            super(size);
            this.be = be;
        }

        @Override
        public int getSlotLimit(int slot) {
            return be.getStackLimit();
        }

        @Override
        protected int getStackLimit(int slot, ItemStack stack) {
            return getSlotLimit(slot);
        }

        @Override
        public CompoundTag serializeNBT(HolderLookup.Provider provider) {
            ListTag items = new ListTag();
            for (int i = 0; i < this.stacks.size(); i++) {
                ItemStack stack = this.stacks.get(i);
                if (!stack.isEmpty()) {
                    CompoundTag itemTag = (CompoundTag) StackCodecs.OVERSIZED_ITEM_STACK_CODEC
                            .encodeStart(provider.createSerializationContext(NbtOps.INSTANCE), stack)
                            .getOrThrow();
                    itemTag.putInt("Slot", i);
                    items.add(itemTag);
                }
            }
            CompoundTag nbt = new CompoundTag();
            nbt.put("Items", items);
            nbt.putInt("Size", this.stacks.size());
            return nbt;
        }

        @Override
        public void deserializeNBT(HolderLookup.Provider provider, CompoundTag nbt) {
            setSize(nbt.contains("Size", Tag.TAG_INT) ? nbt.getInt("Size") : this.stacks.size());
            ListTag items = nbt.getList("Items", Tag.TAG_COMPOUND);
            for (int i = 0; i < items.size(); i++) {
                CompoundTag itemTag = items.getCompound(i);
                int slot = itemTag.getInt("Slot");
                if (slot >= 0 && slot < this.stacks.size()) {
                    StackCodecs.OVERSIZED_ITEM_STACK_CODEC
                            .parse(provider.createSerializationContext(NbtOps.INSTANCE), itemTag)
                            .resultOrPartial(err -> LOGGER.error("Failed to load farm output item in slot {}: {}", slot, err))
                            .ifPresent(stack -> this.stacks.set(slot, stack));
                }
            }
            onLoad();
        }
    }

    /**
     * Energy storage that can receive FE from the outside but cannot be extracted externally;
     * internal consumption bypasses {@link #canExtract()} via {@link #consumeEnergy(int, boolean)}.
     * Capacity is dynamic (efficiency upgrade).
     */
    static class MachineEnergyStorage extends EnergyStorage {
        private final FarmBlockEntity be;

        MachineEnergyStorage(FarmBlockEntity be) {
            super(BASE_ENERGY_CAPACITY, MAX_ENERGY_RECEIVE, 0);
            this.be = be;
        }

        @Override
        public int getMaxEnergyStored() {
            return be.getEnergyCapacity();
        }

        @Override
        public int receiveEnergy(int toReceive, boolean simulate) {
            if (!canReceive() || toReceive <= 0) {
                return 0;
            }
            int capacity = be.getEnergyCapacity();
            int received = Math.min(Math.min(be.getMaxEnergyReceive(), toReceive), Math.max(0, capacity - this.energy));
            if (!simulate) {
                this.energy += received;
            }
            return received;
        }

        int consumeEnergy(int amount, boolean simulate) {
            int consumed = Math.min(this.energy, amount);
            if (!simulate) {
                this.energy -= consumed;
            }
            return consumed;
        }

        void setEnergy(int value) {
            this.energy = Math.max(0, Math.min(be.getEnergyCapacity(), value));
        }

        void clampEnergy() {
            this.energy = Math.min(this.energy, be.getEnergyCapacity());
        }
    }
}
