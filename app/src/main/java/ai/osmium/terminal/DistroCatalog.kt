package ai.osmium.terminal

data class LinuxDistro(
    val id: String,
    val name: String,
    val subtitle: String,
    val rootfsUrl: String,
    val shellPath: String,
    val approxSizeMb: Int,
    val supportsAptGui: Boolean = false
)

object DistroCatalog {
    // Verified Android NDK static proot (arm64-v8a): contains proot, loader, loader-m32
    const val PROOT_ARM64_ZIP =
        "https://github.com/ahmed-alnassif/proot/releases/download/v26.10.08-a179d3e/proot-aarch64.zip"

    val DISTROS = listOf(
        LinuxDistro(
            id = "ubuntu",
            name = "Ubuntu 24.04.5 LTS",
            subtitle = "Canonical Noble arm64 · apt, XFCE4/VNC GUI, python3, node, git",
            rootfsUrl = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz",
            shellPath = "/bin/bash",
            approxSizeMb = 30,
            supportsAptGui = true
        ),
        LinuxDistro(
            id = "alpine",
            name = "Alpine Linux 3.25.1",
            subtitle = "Siêu nhẹ aarch64 · apk, musl, khởi động tức thì",
            rootfsUrl = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64/alpine-minirootfs-3.25.1-aarch64.tar.gz",
            shellPath = "/bin/sh",
            approxSizeMb = 4,
            supportsAptGui = false
        ),
        LinuxDistro(
            id = "arch",
            name = "Arch Linux ARM",
            subtitle = "Rolling release aarch64 · pacman, gcc, dev toolchain",
            rootfsUrl = "http://os.archlinuxarm.org/os/ArchLinuxARM-aarch64-latest.tar.gz",
            shellPath = "/bin/bash",
            approxSizeMb = 450,
            supportsAptGui = false
        )
    )

    fun byId(id: String): LinuxDistro? = DISTROS.firstOrNull { it.id == id }
}
