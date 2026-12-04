#!/usr/bin/env python3
"""NotSupported results of a CTS run by test group and reason category.

Usage: notsupported.py TestResults-*.qpa ...  (one file per fraction)
"""
import collections
import re
import sys

BEGIN = re.compile(r"^#beginTestCaseResult (\S+)")
RESULT = re.compile(r'<Result StatusCode="([^"]+)">(.*?)</Result>')
WHERE = re.compile(r"\s+at \S+:\d+$")


# Patterns in the CTS's NotSupported messages. Optional Vulkan 1.0 features and limits
# (VkPhysicalDeviceFeatures, VkPhysicalDeviceLimits):
OPTIONAL_10 = re.compile("|".join([
    r"dualSrcBlend", r"[Tt]essellation", r"[Gg]eometry", r"[Pp]ipeline statistics",
    r"[Vv]ariable multisample rate", r"variableMultisampleRate", r"[Vv]ertex pipeline stores",
    r"vertexPipelineStoresAndAtomics", r"fragmentStoresAndAtomics", r"[Ff]ragment shader stores",
    r"SSBO and image writes not supported", r"[Ss]parse", r"shaderFloat64", r"shaderInt64",
    r"shaderInt16", r"logicOp", r"[Ll]ogic operations", r"depthBounds", r"depthClamp",
    r"depthBiasClamp", r"wideLines", r"largePoints", r"multiViewport", r"samplerAnisotropy",
    r"textureCompression", r"occlusionQueryPrecise", r"shaderClipDistance", r"shaderCullDistance",
    r"sampleRateShading", r"[Ss]ample (rate )?shading", r"independentBlend", r"fillModeNonSolid",
    r"imageCubeArray", r"shaderStorageImage", r"[Mm]ultisampled storage images",
    r"ArrayDynamicIndexing", r"[Dd]ynamic indexing", r"robustBufferAccess", r"alphaToOne",
    r"drawIndirectFirstInstance", r"multiDrawIndirect", r"fullDrawIndexUint32",
    r"shaderResourceMinLod", r"shaderResourceResidency", r"inheritedQueries",
    r"standardSampleLocations"]))
# Extensions and Vulkan 1.1+ core features:
NEWER = re.compile("|".join([
    r"\bVK_[A-Z0-9]+_\w+", r"Vulkan 1\.[1-4]", r"than or equal to 1\.[1-4]", r"API version",
    r"apiVersion", r"SPIR-V higher", r"[Ss]ubgroup", r"shaderFloat16", r"[Ss]calar block layout",
    r"scalarBlockLayout", r"std430", r"8-bit", r"8BitAccess", r"16-bit storage",
    r"[Dd]escriptor indexing", r"[Bb]uffer device address", r"[Pp]hysical storage buffer",
    r"[Tt]imeline semaphore", r"[Dd]ynamic rendering", r"[Ss]ynchronization2",
    r"[Mm]esh ?[Ss]hader",
    r"[Rr]ay [Tt]racing", r"rayTracing", r"rayQuery", r"[Yy]cbcr", r"[Cc]ustom border colou?r",
    r"customBorderColor", r"[Oo]paque black with non-identity swizzle", r"nullDescriptor",
    r"extendedDynamicState", r"vertexInputDynamicState", r"robustImageAccess", r"robustness2",
    r"longVector", r"customResolve"]))
LIMIT = re.compile(r"limit|[Mm]ax|[Mm]in|samples|sample count|dimensions|[Ii]mage (size|type)"
                   r"|[Nn]umber of descriptor sets")


def category(reason):
    r = WHERE.sub("", reason)
    if re.search(r"[Qq]ueue", r):
        return "queue families (one universal queue)"
    if NEWER.search(r):
        return "beyond Vulkan 1.0 (extension or 1.1+ core)"
    if OPTIONAL_10.search(r):
        return "optional Vulkan 1.0 feature"
    if re.search(r"[Ff]ormat", r):
        return "format or format feature"
    if re.search(r"[Ff]eature", r):
        return "optional Vulkan 1.0 feature"
    if LIMIT.search(r):
        return "limit, sample count or size"
    return "other: " + r[:70]


def feature(reason):
    """The extension or feature a reason names, so one feature's wordings count together."""
    r = WHERE.sub("", reason)
    m = re.search(r"VK_[A-Z]+_\w+", r)
    if m:
        return m.group(0)
    m = re.search(r"core feature is not supported: (\w+)", r)
    if m:
        return m.group(1)
    if re.search(r"[Qq]ueue", r):
        return "a second queue family"
    if re.match(r"Vulkan \d+\.\d+ not supported", r):
        return "a newer Vulkan version"
    return re.sub(r"\d+", "N", r)[:60]


def main(paths):
    by_feature = collections.Counter()
    by_group = collections.defaultdict(collections.Counter)
    statuses = collections.Counter()
    seen = set()
    for path in paths:
        case = None
        with open(path, errors="replace") as f:
            for line in f:
                m = BEGIN.match(line)
                if m:
                    case = m.group(1)
                    continue
                m = RESULT.search(line)
                if not m or case is None:
                    continue
                status, reason = m.groups()
                if case.startswith("dEQP-VK.info.") and case in seen:
                    case = None
                    continue
                seen.add(case)
                statuses[status] += 1
                if status == "NotSupported":
                    group = case.split(".")[1]
                    by_group[group][category(reason)] += 1
                    by_feature[feature(reason)] += 1
                case = None
    print("statuses:", dict(statuses), "unique cases:", sum(statuses.values()))
    total = collections.Counter()
    for g in by_group.values():
        total.update(g)
    print(f"\nNotSupported {sum(total.values()):,} by category:")
    for c, n in sorted(total.items(), key=lambda x: -x[1]):
        if c.startswith("other"):
            continue
        print(f"  {n:>9,}  {c}")
    other = sum(n for c, n in total.items() if c.startswith("other"))
    largest = max((n, c) for c, n in total.items() if c.startswith("other"))
    print(f"  {other:>9,}  other (largest: {largest[1][7:]}, {largest[0]:,})")
    for group in ("pipeline", "api"):
        g = by_group.get(group, collections.Counter())
        print(f"\n{group}: {sum(g.values()):,} NotSupported")
        for c, n in g.most_common(8):
            print(f"  {n:>9,}  {c}")
    print(f"\nNotSupported by extension or feature, largest 30:")
    for c, n in by_feature.most_common(30):
        print(f"  {n:>9,}  {100 * n / sum(by_feature.values()):4.1f}%  {c}")


if __name__ == "__main__":
    main(sys.argv[1:])
