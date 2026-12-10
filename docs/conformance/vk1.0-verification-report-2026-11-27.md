

## Automated verification report


### Summary

Recorded errors:   0
<br>
Recorded warnings: 0
<br>
<span style="color:green">No errors or warnings detected. Verification PASSED.</span>
<br>

### Preliminary steps

<span style="color:blue">MESG</span>: VK10\_Borg.tgz: Unpacking to /mnt/work/cts-sub/verify-1210/untar ...<br>
<span style="color:blue">MESG</span>: VK10\_Borg.tgz: Unpacking done.<br>
<span style="color:blue">MESG</span>: Looking for STATEMENT<br>
<span style="color:green">PASS</span>: STATEMENT-XOrgFoundation: STATEMENT found<br>
<span style="color:blue">MESG</span>: Looking for CONFORM\_VERSION<br>
<span style="color:green">PASS</span>: STATEMENT-XOrgFoundation: CONFORM\_VERSION found vulkan-cts-1.4.7.1<br>
<span style="color:blue">MESG</span>: VK10\_Borg.tgz: Started verification for Vulkan 1.0<br>

### Package verification

<span style="color:blue">MESG</span>: Verifying against vulkan-cts-1.4.7.1<br>
<span style="color:blue">MESG</span>: Fetching HEAD commit of vulkan-cts-1.4.7.1.<br>
<span style="color:blue">MESG</span>: Successfully fetched HEAD commit of vulkan-cts-1.4.7.1<br>
<span style="color:blue">MESG</span>: STATEMENT-XOrgFoundation: Verifying STATEMENT<br>
<span style="color:green">PASS</span>: STATEMENT-XOrgFoundation: Verification of STATEMENT PASSED<br>

```
CONFORM_VERSION:	vulkan-cts-1.4.7.1
PRODUCT:			Borg GPU on Digilent Nexys Video (Artix-7 FPGA), borgvk (Mesa)
CPU:				AMD Ryzen Threadripper 1920X (x86_64 host)
OS:					Arch Linux, Linux 7.3.6

```


<span style="color:blue">MESG</span>: Verifying git status files.<br>
<span style="color:green">PASS</span>: Verification of git status files PASSED<br>
<span style="color:blue">MESG</span>: Verifying git log files<br>
<span style="color:green">PASS</span>: HEAD of vulkan-cts-1.4.7.1 is present in git log<br>
<span style="color:blue">MESG</span>: vulkan-cts-git-log.txt: git log contains:<br>

```
commit 4bb146afb8f3860d9a5b80b0d56bf890f63650d0
Author: Andreas Wendleder <andreas.wendleder@proton.me>
Date:   Fri Nov 27 01:49:29 2026 +0100

    Enable pipeline creation cache control only when supported
    
    Device::create in the object management tests enabled
    VK_EXT_pipeline_creation_cache_control on every pre-1.3 device since the
    extension list is passed to vkCreateDevice. Devices without the extension
    fail with VK_ERROR_EXTENSION_NOT_PRESENT.
    
    Affects:
    dEQP-VK.api.object_management.*.device
    
    Components: Vulkan

commit 426736cb590e3baca68a78fe4183ca8d89315cc7
Author: Andreas Wendleder <andreas.wendleder@proton.me>
Date:   Thu Nov 26 16:01:07 2026 +0100

    Require VK_KHR_create_renderpass2 in mixed_sample_count_subpasses
    
    The renderpass2 variant of the test did not check for the extension, so
    on a Vulkan 1.0 device without it RenderPassWrapper called
    vkCreateRenderPass2 through a null pointer and the test crashed.
    
    Components: Vulkan
    
    VK-GL-CTS public issue: 663
    
    Affects:
    dEQP-VK.renderpasses.renderpass2.*.mixed_sample_count.mixed_sample_count_subpasses

commit 0d18b347943e5e843529a05c95220e27fe30c538
Author: Khronos: Lorenzo Dal Col <lorenzo@khronosgroup.org>
Date:   Fri Oct 23 11:31:28 2026 +0200

    Allow conformance version 1.4.7.1
    
    Change-Id: Ia42fad7e229a9a4786c92d0d52ddeddcf74b5139

```


<span style="color:blue">MESG</span>: vulkan-cts-git-log.txt: Log is not empty<br>
<span style="color:green">PASS</span>: Verification of git log files PASSED<br>
<span style="color:blue">MESG</span>: Verifying patches<br>
<span style="color:green">PASS</span>: Verification of patches PASSED<br>
<span style="color:blue">MESG</span>: Applying 2 patches to /mnt/work/cts-sub/verify-1210/cts<br>
<span style="color:blue">MESG</span>: Fetching mustpass for vulkan-cts-1.4.7.1.<br>
<span style="color:blue">MESG</span>: Successfully fetched mustpass for vulkan-cts-1.4.7.1, num tests 3215124<br>
<span style="color:blue">MESG</span>: Verifying test logs<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-0-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-0-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-0-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-0-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-1-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: Still reading results (198882 so far)<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-1-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-1-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-1-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-10-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-10-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-10-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-10-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-11-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: Still reading results (148329 so far)<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-11-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-11-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-11-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-12-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-12-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-12-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-12-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-13-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-13-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-13-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-13-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-14-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-14-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-14-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-14-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-15-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: Still reading results (131386 so far)<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-15-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-15-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-15-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-2-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-2-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-2-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-2-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-3-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-3-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-3-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-3-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-4-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-4-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-4-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-4-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-5-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-5-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-5-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-5-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-6-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-6-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-6-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-6-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-7-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-7-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-7-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-7-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-8-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-8-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-8-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-8-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-9-of-16.qpa: Reading results.<br>
<span style="color:blue">MESG</span>: Still reading results (149756 so far)<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-9-of-16.qpa: Verifying file integrity.<br>
<span style="color:blue">MESG</span>: Verifying sessionInfo<br>
<span style="color:green">PASS</span>: Test log releaseName matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:green">PASS</span>: Test log releaseId matches the HEAD commit from git log: 4bb146afb8f3860d9a5b80b0d56bf890f63650d0<br>
<span style="color:blue">MESG</span>: TestResults-x86\_64-9-of-16.qpa: Verifying vk-fraction-mandatory-tests.txt results.<br>
<span style="color:green">PASS</span>: TestResults-x86\_64-9-of-16.qpa: Verification of vk-fraction-mandatory-tests.txt results PASSED<br>
<span style="color:blue">MESG</span>: Verifying vk-default.txt results.<br>
<span style="color:green">PASS</span>: Verification of vk-default.txt results PASSED<br>
<span style="color:green">PASS</span>: Verification of test logs PASSED<br>

### Legend<br>
<span style="color:blue">MESG</span>: Informative message. Doesn't affect verification status.<br>
<span style="color:orange">WARN</span>: Warning found in the package. Manual review required.<br>
<span style="color:red">FAIL</span>: Error found in the package. Verification step failed.<br>
<span style="color:green">PASS</span>: Verification step succeeded.<br>

### Timestamps
_This report is generated on 2026-12-10T14:03:01.115733._