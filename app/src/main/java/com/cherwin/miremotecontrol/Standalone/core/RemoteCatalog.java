package com.cherwin.miremotecontrol.Standalone.core;

import android.content.Context;
import android.content.res.AssetManager;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.annotations.SerializedName;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 按“设备类型→品牌→遥控器型号”关系读取 assets 码库。
 *
 * <p>每一级只能使用上一级 JSON 中的显式 ID。当前页面只读取当前级索引，下一级资源
 * 是否完整会延迟到用户进入下一级页面后检查，避免一个损坏资源隐藏同级其他条目。</p>
 */
public final class RemoteCatalog {
    /** Gson 数据绑定实例。 */
    private static final Gson GSON = new Gson();
    /** Android assets 访问器。 */
    private final AssetManager assets;
    /** 设备列表缓存。 */
    private volatile List<DeviceDefinition> deviceCache;
    /** 设备编号到品牌列表的缓存。 */
    private final Map<Integer, List<BrandDefinition>> brandCache = new LinkedHashMap<>();
    /** 品牌稳定编号到遥控器列表的缓存。 */
    private final Map<String, List<RemoteSummary>> remoteCache = new LinkedHashMap<>();
    /** 品牌稳定编号到匹配测试列表的缓存。 */
    private final Map<String, List<MatchTest>> matchCache = new LinkedHashMap<>();

    /**
     * 创建严格索引码库仓库。
     *
     * @param context Android 上下文
     */
    public RemoteCatalog(Context context) {
        this.assets = context.getApplicationContext().getAssets();
    }

    /**
     * 加载一级设备类型列表。
     *
     * @return 保持 devices.json 原始顺序的设备列表
     * @throws IOException 文件缺失、目录冲突或 JSON 无效
     */
    public synchronized List<DeviceDefinition> loadDevices() throws IOException {
        if (deviceCache != null) return deviceCache;
        DevicesResponse response = read("devices.json", DevicesResponse.class);
        if (response == null || response.data == null) throw new IOException("devices.json 缺少 data 数组");
        String[] rootEntries = requireList("");
        List<DeviceDefinition> result = new ArrayList<>();
        for (DeviceDto dto : response.data) {
            String prefix = dto.deviceId + "_";
            List<String> matches = matchingIndexes(rootEntries, prefix);
            String index = matches.size() == 1 ? matches.get(0) : prefix + "missing.json";
            String directory = index.substring(0, index.length() - ".json".length());
            String error = matches.size() == 1 ? null
                    : prefix + " 应唯一对应一个设备索引，实际为 " + matches;
            result.add(new DeviceDefinition(dto.deviceId, localizedName(dto.language, "设备 " + dto.deviceId),
                    index, directory, dto.longPressedMatch != 0, error));
        }
        deviceCache = List.copyOf(result);
        return deviceCache;
    }

    /**
     * 加载指定设备的二级品牌列表。
     *
     * @param device 一级页面选择的设备
     * @return 按索引顺序去重后的品牌列表
     * @throws IOException 品牌索引或品牌文件关系不完整
     */
    public synchronized List<BrandDefinition> loadBrands(DeviceDefinition device) throws IOException {
        if (device.getChildLoadError() != null) throw new IOException(device.getChildLoadError());
        List<BrandDefinition> cached = brandCache.get(device.getDeviceId());
        if (cached != null) return cached;
        JsonElement data = readObject(device.getIndexAssetName()).get("data");
        if (data == null || !data.isJsonArray()) {
            List<BrandDefinition> empty = List.of();
            brandCache.put(device.getDeviceId(), empty);
            return empty;
        }
        String[] files = requireList(device.getAssetDirectory());
        LinkedHashMap<Integer, BrandDefinition> unique = new LinkedHashMap<>();
        for (JsonElement element : data.getAsJsonArray()) {
            BrandDto dto = GSON.fromJson(element, BrandDto.class);
            if (unique.containsKey(dto.brandId)) continue;
            String suffix = "_" + dto.brandId + ".json";
            List<String> matches = matchingSuffixes(files, suffix);
            String file = matches.size() == 1 ? matches.get(0) : "missing" + suffix;
            String error = matches.size() == 1 ? null
                    : "品牌后缀 " + suffix + " 应唯一对应一个文件，实际为 " + matches;
            unique.put(dto.brandId, new BrandDefinition(dto.deviceId, dto.brandId,
                    blankFallback(dto.name, "品牌 " + dto.brandId), dto.priority,
                    device.getAssetDirectory() + "/" + file, error));
        }
        List<BrandDefinition> result = List.copyOf(unique.values());
        brandCache.put(device.getDeviceId(), result);
        return result;
    }

    /**
     * 加载品牌显式引用的三级遥控器列表。
     *
     * @param device 所属设备
     * @param brand 二级页面选择的品牌
     * @return 匹配树型号在前、others 型号在后的去重列表
     * @throws IOException 品牌或型号文件不可读取
     */
    public synchronized List<RemoteSummary> loadRemotes(DeviceDefinition device, BrandDefinition brand)
            throws IOException {
        if (brand.getChildLoadError() != null) throw new IOException(brand.getChildLoadError());
        List<RemoteSummary> cached = remoteCache.get(brand.getStableId());
        if (cached != null) return cached;
        JsonObject brandData = dataObject(readObject(brand.getAssetPath()), brand.getAssetPath());
        LinkedHashMap<String, RemoteReference> references = new LinkedHashMap<>();
        JsonObject tree = objectOrNull(brandData.get("tree"));
        if (tree != null) {
            JsonArray nodes = arrayOrNull(tree.get("nodes"));
            if (nodes != null) for (JsonElement nodeElement : nodes) {
                JsonObject node = nodeElement.getAsJsonObject();
                JsonArray ids = arrayOrNull(node.get("keysetids"));
                if (ids == null) continue;
                for (JsonElement idElement : ids) {
                    String id = idElement.getAsString();
                    references.putIfAbsent(id, new RemoteReference(id, sourceFromId(id), references.size()));
                }
            }
        }
        JsonArray others = arrayOrNull(brandData.get("others"));
        if (others != null) for (JsonElement otherElement : others) {
            JsonObject other = otherElement.getAsJsonObject();
            String id = string(other, "_id", null);
            if (id == null) continue;
            RemoteReference incoming = new RemoteReference(id,
                    string(other, "source", sourceFromId(id)), integer(other, "order", references.size()));
            references.putIfAbsent(id, incoming);
        }

        List<RemoteSummary> result = new ArrayList<>();
        for (RemoteReference reference : references.values()) {
            result.add(new RemoteSummary(reference.modelId, reference.source, reference.order,
                    0, 0, 0, true, null));
        }
        List<RemoteSummary> immutable = List.copyOf(result);
        remoteCache.put(brand.getStableId(), immutable);
        return immutable;
    }

    /**
     * 一次逐个匹配测试：发送一帧测试信号，命中后候选型号缩小到
     * {@link #getCandidateModelIds()}。
     *
     * <p>来自品牌匹配树（tree）的测试直接携带正/反码；来自 others 型号列表的测试
     * {@link #getCode()} 为 null，表示需要先按候选型号加载完整定义再生成电源测试帧。</p>
     */
    public static final class MatchTest {
        /** 测试按键原始键名，多为 power。 */
        private final String keyId;
        /** 载波频率，单位 Hz；小于等于 0 表示未提供，发送时用默认值。 */
        private final int frequency;
        /** 正码；null 表示加载候选型号后生成测试帧。 */
        private final String code;
        /** 可选反码，与正码轮换发送。 */
        private final String reverseCode;
        /** 命中后剩余的候选型号 ID（保持品牌文件顺序、已去重）。 */
        private final List<String> candidateModelIds;

        /** 创建一次匹配测试。 */
        public MatchTest(String keyId, int frequency, String code, String reverseCode,
                         List<String> candidateModelIds) {
            this.keyId = keyId;
            this.frequency = frequency;
            this.code = code;
            this.reverseCode = reverseCode;
            this.candidateModelIds = candidateModelIds == null
                    ? List.of() : List.copyOf(candidateModelIds);
        }

        public String getKeyId() { return keyId; }
        public int getFrequency() { return frequency; }
        public String getCode() { return code; }
        public String getReverseCode() { return reverseCode; }
        public List<String> getCandidateModelIds() { return candidateModelIds; }
        /** @return 是否直接携带测试码（匹配树节点），否则需加载型号生成。 */
        public boolean hasCode() { return code != null && !code.isBlank(); }
    }

    /**
     * 加载品牌的有序逐个匹配测试列表。
     *
     * <p>品牌有匹配树时按 root 节点 {@code children_index} 的顺序取第一层测试节点，
     * 每项携带节点 {@code keyid}/{@code ir_zip_key}（及可选 {@code ir_zip_key_r}）/
     * {@code frequency}/{@code keysetids}；无匹配树（或树上没有可用节点）时按
     * {@code others} 顺序每型号一项，code 为 null、候选只有该型号本身。
     * 无 code 且无候选的节点跳过。</p>
     *
     * @param device 所属设备
     * @param brand 二级页面选择的品牌
     * @return 有序测试列表；品牌没有任何可用型号时为空列表
     * @throws IOException 品牌文件不可读取
     */
    public synchronized List<MatchTest> loadMatchTests(DeviceDefinition device, BrandDefinition brand)
            throws IOException {
        if (brand.getChildLoadError() != null) throw new IOException(brand.getChildLoadError());
        List<MatchTest> cached = matchCache.get(brand.getStableId());
        if (cached != null) return cached;
        JsonObject brandData = dataObject(readObject(brand.getAssetPath()), brand.getAssetPath());
        List<MatchTest> result = treeMatchTests(brandData);
        if (result.isEmpty()) result = othersMatchTests(brandData);
        List<MatchTest> immutable = List.copyOf(result);
        matchCache.put(brand.getStableId(), immutable);
        return immutable;
    }

    /** @return 匹配树第一层测试节点（root 的 children 顺序）；无树时为空列表。 */
    private static List<MatchTest> treeMatchTests(JsonObject brandData) {
        List<MatchTest> result = new ArrayList<>();
        JsonObject tree = objectOrNull(brandData.get("tree"));
        JsonArray nodes = tree == null ? null : arrayOrNull(tree.get("nodes"));
        if (nodes == null || nodes.isEmpty()) return result;
        // children_index 引用的是节点 index 字段，不一定等于数组位置。
        Map<Integer, JsonObject> byIndex = new LinkedHashMap<>();
        JsonObject root = null;
        for (int i = 0; i < nodes.size(); i++) {
            JsonElement element = nodes.get(i);
            if (!element.isJsonObject()) continue;
            JsonObject node = element.getAsJsonObject();
            byIndex.put(integer(node, "index", i), node);
            if (root == null && integer(node, "parent_index", 0) == -1) root = node;
        }
        if (root == null) {
            JsonElement first = nodes.get(0);
            if (!first.isJsonObject()) return result;
            root = first.getAsJsonObject();
        }
        JsonArray children = arrayOrNull(root.get("children_index"));
        if (children == null) return result;
        for (JsonElement childElement : children) {
            JsonObject node;
            try {
                node = byIndex.get(childElement.getAsInt());
            } catch (RuntimeException ignored) {
                continue;
            }
            if (node == null) continue;
            String code = string(node, "ir_zip_key", null);
            List<String> candidates = new ArrayList<>();
            JsonArray ids = arrayOrNull(node.get("keysetids"));
            if (ids != null) for (JsonElement idElement : ids) {
                if (!idElement.isJsonPrimitive()) continue;
                String id = idElement.getAsString();
                if (id != null && !id.isBlank() && !candidates.contains(id)) candidates.add(id);
            }
            if ((code == null || code.isBlank()) && candidates.isEmpty()) continue;
            result.add(new MatchTest(blankFallback(string(node, "keyid", null), "power"),
                    integer(node, "frequency", 0), code,
                    string(node, "ir_zip_key_r", null), candidates));
        }
        return result;
    }

    /** @return others 型号逐个测试（code 为 null，加载型号后生成电源帧）。 */
    private static List<MatchTest> othersMatchTests(JsonObject brandData) {
        List<MatchTest> result = new ArrayList<>();
        JsonArray others = arrayOrNull(brandData.get("others"));
        if (others == null) return result;
        for (JsonElement otherElement : others) {
            if (!otherElement.isJsonObject()) continue;
            JsonObject other = otherElement.getAsJsonObject();
            String id = string(other, "_id", null);
            if (id == null || id.isBlank()) continue;
            result.add(new MatchTest("power", integer(other, "frequency", 0),
                    null, null, List.of(id)));
        }
        return result;
    }

    /**
     * 按型号 ID 直接加载完整遥控器定义（匹配流程命中候选时使用）。
     *
     * @param device 所属设备
     * @param modelId 型号 ID（来自匹配树 keysetids 或 others._id）
     * @return 完整遥控器定义
     * @throws IOException 型号文件缺失或 ID 不一致
     */
    public RemoteDefinition loadRemoteByModelId(DeviceDefinition device, String modelId)
            throws IOException {
        return loadRemote(device, new RemoteSummary(modelId, sourceFromId(modelId),
                0, 0, 0, 0, true, null));
    }

    /**
     * 加载四级页面的一套完整遥控器控制项。
     *
     * @param device 所属设备
     * @param summary 三级页面选择的型号
     * @return 完整遥控器定义
     * @throws IOException 型号文件缺失或 ID 不一致
     */
    public RemoteDefinition loadRemote(DeviceDefinition device, RemoteSummary summary) throws IOException {
        JsonObject model = loadModelObject(device, summary.getModelId());
        JsonObject key = objectOrNull(model.get("key"));
        String source = string(model, "source", summary.getSource());
        int frequency = integer(model, "frequency", summary.getFrequency());
        int modelType = integer(model, "type", summary.getModelType());
        String reason = unavailableReason(device.getDeviceId(), source, modelType,
                frequency, key == null ? 0 : key.size());
        boolean statefulAc = device.getDeviceId() == 3 && "kk".equalsIgnoreCase(source)
                && modelType == 2;
        AcConfiguration acConfiguration = statefulAc
                ? AcConfiguration.parse(summary.getModelId(), key) : null;
        List<RemoteCommand> commands = statefulAc ? List.of() : fixedCommands(key, reason);
        return new RemoteDefinition(device.getDeviceId(), summary.getModelId(), source,
                frequency, commands, reason, acConfiguration);
    }

    /** @return 固定码 JSON 对象转换出的正反码控制项。 */
    private static List<RemoteCommand> fixedCommands(JsonObject key, String modelReason) {
        if (key == null) return List.of();
        List<RemoteCommand> result = new ArrayList<>();
        for (Map.Entry<String, JsonElement> entry : key.entrySet()) {
            String name = entry.getKey();
            if (name.endsWith("_r") || !entry.getValue().isJsonPrimitive()
                    || !entry.getValue().getAsJsonPrimitive().isString()) continue;
            String reverseName = name + "_r";
            String reverse = key.has(reverseName) && key.get(reverseName).isJsonPrimitive()
                    ? key.get(reverseName).getAsString() : null;
            String forward = entry.getValue().getAsString();
            String itemReason = modelReason;
            if (itemReason == null) {
                try {
                    FixedIrDecoder.decode(forward);
                    if (reverse != null) FixedIrDecoder.decode(reverse);
                } catch (IllegalArgumentException error) {
                    itemReason = "原始红外码无效：" + error.getMessage();
                }
            }
            result.add(new RemoteCommand(name, RemoteKeyLabels.labelFor(name),
                    itemReason == null ? "原始键名：" + name : itemReason,
                    forward, reverse, itemReason == null));
        }
        return result;
    }

    /** @return 根据明确范围规则计算型号不可用原因。 */
    private static String unavailableReason(int deviceId, String source, int modelType,
                                            int frequency, int count) {
        if (deviceId == 3 && "kk".equalsIgnoreCase(source) && modelType == 2) {
            if (frequency <= 0) return "型号缺少有效载波频率";
            if (count == 0) return "型号文件没有控制项";
            return null;
        }
        if (count == 0) return "型号文件没有控制项";
        if (frequency <= 0) return "型号缺少有效载波频率";
        return null;
    }

    /** @return 精确读取并校验 models/modelId.json。 */
    private JsonObject loadModelObject(DeviceDefinition device, String modelId) throws IOException {
        String path = device.getAssetDirectory() + "/models/" + modelId + ".json";
        JsonObject model = dataObject(readObject(path), path);
        String embeddedId = string(model, "_id", null);
        if (embeddedId != null && !modelId.equals(embeddedId)) {
            throw new IOException(path + " 的 data._id 与索引不一致");
        }
        return model;
    }

    /** @return 从 assets 读取 Gson 数据对象。 */
    private <T> T read(String path, Class<T> type) throws IOException {
        try (Reader reader = new InputStreamReader(assets.open(path), StandardCharsets.UTF_8)) {
            return GSON.fromJson(reader, type);
        } catch (RuntimeException error) {
            throw new IOException("无法解析 " + path, error);
        }
    }

    /** @return 从 assets 读取 JSON 根对象。 */
    private JsonObject readObject(String path) throws IOException {
        try (Reader reader = new InputStreamReader(assets.open(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (RuntimeException error) {
            throw new IOException("无法解析 " + path, error);
        }
    }

    /** @return 响应根对象中的 data 对象。 */
    private static JsonObject dataObject(JsonObject response, String path) throws IOException {
        JsonObject data = objectOrNull(response.get("data"));
        if (data == null) throw new IOException(path + " 缺少 data 对象");
        return data;
    }

    /** @return assets 目录项；系统返回 null 时抛出明确错误。 */
    private String[] requireList(String path) throws IOException {
        String[] result = assets.list(path);
        if (result == null) throw new IOException("无法列出 assets/" + path);
        return result;
    }

    /**
     * 根据设备编号解析唯一品牌索引文件。
     *
     * <p>空品牌设备的同名目录不会被 Android assets 打包，因此设备资源目录由索引文件名
     * 推导，不能要求根目录列表中一定存在空目录。</p>
     */
    private static List<String> matchingIndexes(String[] entries, String prefix) {
        List<String> matches = new ArrayList<>();
        for (String entry : entries) {
            if (entry.startsWith(prefix) && entry.endsWith(".json")) matches.add(entry);
        }
        return matches;
    }

    /** @return 根据品牌 ID 文件名后缀查找全部候选品牌文件。 */
    private static List<String> matchingSuffixes(String[] entries, String suffix) {
        List<String> matches = new ArrayList<>();
        for (String entry : entries) if (entry.endsWith(suffix)) matches.add(entry);
        return matches;
    }

    /** @return 优先选择简体中文的本地化名称。 */
    private static String localizedName(List<LocalizedNameDto> values, String fallback) {
        if (values == null) return fallback;
        for (LocalizedNameDto value : values) if ("cn".equalsIgnoreCase(value.locale)) {
            return blankFallback(value.name, fallback);
        }
        return values.isEmpty() ? fallback : blankFallback(values.get(0).name, fallback);
    }

    /** @return 从型号 ID 前缀推导固定码来源，仅用于 tree 未携带 source 时展示。 */
    private static String sourceFromId(String id) {
        int separator = id == null ? -1 : id.indexOf('_');
        return separator > 0 ? id.substring(0, separator).toLowerCase(Locale.ROOT) : "unknown";
    }

    private static String blankFallback(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static JsonObject objectOrNull(JsonElement value) {
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    private static JsonArray arrayOrNull(JsonElement value) {
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : null;
    }

    private static String string(JsonObject object, String name, String fallback) {
        JsonElement value = object == null ? null : object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : fallback;
    }

    private static int integer(JsonObject object, String name, int fallback) {
        try {
            JsonElement value = object == null ? null : object.get(name);
            if (value == null || !value.isJsonPrimitive()) return fallback;
            // 匹配树等字段偶尔以字符串形式给出数字，一并兼容。
            return value.getAsJsonPrimitive().isString()
                    ? Integer.parseInt(value.getAsString().trim()) : value.getAsInt();
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    /** devices.json 响应数据模型。 */
    private static final class DevicesResponse {
        /** 原始设备数组。 */
        List<DeviceDto> data;
    }

    /** devices.json 中的单个设备数据模型。 */
    private static final class DeviceDto {
        /** 设备类型编号。 */
        @SerializedName("deviceid") int deviceId;
        /** 长按匹配标记。 */
        @SerializedName("long_pressed_match") int longPressedMatch;
        /** 多语言设备名称。 */
        List<LocalizedNameDto> language;
    }

    /** 通用本地化名称数据模型。 */
    private static final class LocalizedNameDto {
        /** 本地化名称。 */
        String name;
        /** 原始字段 local 的语言代码。 */
        @SerializedName("local") String locale;
    }

    /** 设备品牌索引中的品牌数据模型。 */
    private static final class BrandDto {
        /** 所属设备编号。 */
        @SerializedName("deviceid") int deviceId;
        /** 品牌编号。 */
        @SerializedName("brandid") int brandId;
        /** 品牌名称。 */
        String name;
        /** 品牌排序优先级。 */
        int priority;
    }

    /** 品牌文件中指向型号的内部引用。 */
    private static final class RemoteReference {
        /** 型号编号。 */
        final String modelId;
        /** 数据来源。 */
        final String source;
        /** 原始顺序。 */
        final int order;

        /** 创建一条内部型号引用。 */
        RemoteReference(String modelId, String source, int order) {
            this.modelId = modelId;
            this.source = source;
            this.order = order;
        }
    }
}
