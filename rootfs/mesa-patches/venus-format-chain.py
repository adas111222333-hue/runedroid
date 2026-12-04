#!/usr/bin/env python3
"""Venus: ask for format properties with the DRM modifier list first in the chain.

The app's GPU server (Termux's virglrenderer in Android mode) takes the
VkDrmFormatModifierPropertiesListEXT out of the chain before calling the phone's driver and puts
it back at the front, so its reply lists it first. Venus decodes a reply by walking the chain
it sent from the current position onwards, so a list that wasn't first made it walk off the
end (crash in vn_decode_VkFormatProperties2_pnext). Putting it first before the call, and
restoring the caller's order after, matches what the server sends; with any other server the
order makes no difference.

usage: venus-format-chain.py <mesa source dir>
"""
import re
import sys

path = sys.argv[1] + "/src/virtio/vulkan/vn_physical_device.c"
src = open(path, encoding="utf-8").read()

call = re.compile(
    r"^(?P<indent>[ \t]*)vn_call_vkGetPhysicalDeviceFormatProperties2\(\s*ring,\s*physicalDevice,"
    r"\s*format,\s*pFormatProperties\);[ \t]*\n",
    re.M,
)
m = call.search(src)
if not m or "rd_mod_list" in src:
    print("!! venus-format-chain: call not found (or already patched) in " + path
          + "; the phone-driver GPU path may crash on format queries")
    sys.exit(0)

i = m.group("indent")
new = f"""{i}/* RuneDroid: the DRM modifier list goes first, where the GPU server's reply has it. */
{i}VkBaseOutStructure *rd_prev = NULL, *rd_mod_list = NULL;
{i}for (VkBaseOutStructure *s = (VkBaseOutStructure *)pFormatProperties; s->pNext; s = s->pNext) {{
{i}   if (s->pNext->sType == VK_STRUCTURE_TYPE_DRM_FORMAT_MODIFIER_PROPERTIES_LIST_EXT) {{
{i}      rd_prev = s;
{i}      rd_mod_list = s->pNext;
{i}      break;
{i}   }}
{i}}}
{i}if (rd_mod_list && rd_prev != (VkBaseOutStructure *)pFormatProperties) {{
{i}   rd_prev->pNext = rd_mod_list->pNext;
{i}   rd_mod_list->pNext = pFormatProperties->pNext;
{i}   pFormatProperties->pNext = rd_mod_list;
{i}}} else {{
{i}   rd_mod_list = NULL;
{i}}}
{m.group(0)}{i}if (rd_mod_list) {{
{i}   pFormatProperties->pNext = rd_mod_list->pNext;
{i}   rd_mod_list->pNext = rd_prev->pNext;
{i}   rd_prev->pNext = rd_mod_list;
{i}}}
"""
src = src[:m.start()] + new + src[m.end():]
open(path, "w", encoding="utf-8").write(src)
print(">> venus-format-chain: patched " + path)
